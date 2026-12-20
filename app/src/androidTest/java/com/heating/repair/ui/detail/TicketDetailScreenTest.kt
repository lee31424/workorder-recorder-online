package com.heating.repair.ui.detail

import android.content.Context
import android.view.KeyEvent
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.heating.repair.data.db.AppDatabase
import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.data.repo.TicketRepository
import com.heating.repair.model.TicketStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

/**
 * 详情页（编辑工单）返回交互测试（instrumented，内存 Room + 注入 ViewModel）：
 * - 无修改：系统返回 / 标题栏返回 直接 onBack
 * - 有未保存修改：系统返回与标题栏返回箭头都弹「放弃未保存的修改？」；继续编辑保留内容；放弃才 onBack
 */
@RunWith(AndroidJUnit4::class)
class TicketDetailScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var database: AppDatabase
    private lateinit var viewModel: TicketDetailViewModel
    private val ticketId = "detail-back-test"

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        runBlocking {
            withContext(Dispatchers.IO) {
                database.ticketDao().upsert(
                    TicketEntity(
                        id = ticketId,
                        community = "原小区",
                        building = "1号楼",
                        content = "详情未保存测试",
                        owner = "测试业主",
                        phone = "13800000000",
                        status = TicketStatus.UNDONE
                    )
                )
            }
        }
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun pressSystemBack() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        composeRule.waitForIdle()
    }

    private fun hideImeIfShown() {
        composeRule.activityRule.scenario.onActivity { activity ->
            val imm = activity.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.hideSoftInputFromWindow(activity.window.decorView.windowToken, 0)
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            var visible = false
            composeRule.activityRule.scenario.onActivity { activity ->
                val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)
                visible = insets?.isVisible(WindowInsetsCompat.Type.ime()) == true
            }
            !visible
        }
        composeRule.waitForIdle()
    }

    private fun waitForDialogShown() {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("放弃未保存的修改？").fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForDialogGone() {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("放弃未保存的修改？").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test
    fun unsavedEdit_backAndTopArrowShowSameDiscardDialog_continueKeepsEdits_discardCallsBackOnce() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = TicketRepository(
            ticketDao = database.ticketDao(),
            historyDao = database.historyDao(),
            deviceId = "ui-test-device"
        )
        viewModel = TicketDetailViewModel(repository, ticketId, null)
        val backCount = AtomicInteger(0)
        composeRule.setContent {
            MaterialTheme {
                TicketDetailScreen(
                    ticketId = ticketId,
                    onBack = { backCount.incrementAndGet() },
                    viewModelOverride = viewModel
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("工单详情").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("detail_community_field").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        // 1) 没有未保存修改：系统返回直接 onBack，不弹确认
        pressSystemBack()
        assertEquals(1, backCount.get())
        composeRule.onAllNodesWithText("放弃未保存的修改？").assertCountEquals(0)

        // 2) 修改小区字段 → 有未保存修改（先收起键盘，模拟返回前键盘已收起的状态）
        composeRule.onNodeWithTag("detail_community_field").performTextInput("新小区")
        hideImeIfShown()
        composeRule.onNodeWithTag("detail_community_field").assertTextContains("新小区", substring = true)

        // 3) 系统返回：弹确认框，不直接 onBack
        pressSystemBack()
        waitForDialogShown()
        assertEquals(1, backCount.get())
        // 4) 继续编辑：弹窗关闭、修改还在
        composeRule.onNodeWithText("继续编辑").performClick()
        waitForDialogGone()
        composeRule.onNodeWithTag("detail_community_field").assertTextContains("新小区", substring = true)
        assertEquals(1, backCount.get())
        // 5) 标题栏返回箭头：同一个确认框
        composeRule.onNodeWithContentDescription("返回").performClick()
        waitForDialogShown()
        assertEquals(1, backCount.get())
        // 6) 放弃：只 onBack 一次
        composeRule.onNodeWithText("放弃").performClick()
        composeRule.waitForIdle()
        assertEquals(2, backCount.get())
    }
}
