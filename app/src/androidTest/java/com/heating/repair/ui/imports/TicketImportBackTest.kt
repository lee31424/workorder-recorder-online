package com.heating.repair.ui.imports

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
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.heating.repair.data.db.AppDatabase
import com.heating.repair.data.repo.TicketRepository
import com.heating.repair.data.settings.SettingsRepository
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

/**
 * 新增工单（粘贴导入）返回交互测试（instrumented，内存 Room + 注入 ViewModel）：
 * - 没有输入/草稿：系统返回 → onBack
 * - 有未保存内容：系统返回 / 标题栏返回箭头都弹「放弃未保存的修改？」；继续编辑保留内容；放弃才 onBack
 * - 清空内容后：返回不再弹确认
 */
@RunWith(AndroidJUnit4::class)
class TicketImportBackTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var database: AppDatabase
    private lateinit var viewModel: ImportViewModel

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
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
    fun unsavedImport_backAndTopArrowShowSameDiscardDialog() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = TicketRepository(
            ticketDao = database.ticketDao(),
            historyDao = database.historyDao(),
            deviceId = "ui-test-device"
        )
        viewModel = ImportViewModel(repository, SettingsRepository(context), fromShare = false)
        val backCount = AtomicInteger(0)
        val savedCount = AtomicInteger(0)
        composeRule.setContent {
            MaterialTheme {
                TicketImportScreen(
                    initialText = "",
                    fromShare = false,
                    onBack = { backCount.incrementAndGet() },
                    onSaved = { savedCount.incrementAndGet() },
                    viewModelOverride = viewModel
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("粘贴报修").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("import_text_input").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        // 1) 没有输入：系统返回直接 onBack
        pressSystemBack()
        assertEquals(1, backCount.get())

        // 2) 输入报修文本（未保存）→ 收起键盘
        composeRule.onNodeWithTag("import_text_input").performTextInput("新小区 3号楼 501 漏水 13800000000")
        hideImeIfShown()
        composeRule.onNodeWithTag("import_text_input").assertTextContains("漏水", substring = true)

        // 3) 系统返回：先弹「放弃未保存的修改？」，不直接 onBack
        pressSystemBack()
        waitForDialogShown()
        assertEquals(1, backCount.get())
        // 4) 继续编辑：弹窗关闭，内容还在
        composeRule.onNodeWithText("继续编辑").performClick()
        waitForDialogGone()
        composeRule.onNodeWithTag("import_text_input").assertTextContains("漏水", substring = true)
        assertEquals(1, backCount.get())
        // 5) 标题栏返回箭头：同一个确认框
        composeRule.onNodeWithContentDescription("返回").performClick()
        waitForDialogShown()
        assertEquals(1, backCount.get())
        // 6) 放弃：onBack 恰好一次，没有触发保存
        composeRule.onNodeWithText("放弃").performClick()
        composeRule.waitForIdle()
        assertEquals(2, backCount.get())
        assertEquals(0, savedCount.get())

        // 7) 清空输入后返回：不再弹确认，直接 onBack
        composeRule.onNodeWithTag("import_text_input").performTextClearance()
        hideImeIfShown()
        composeRule.onAllNodesWithText("放弃未保存的修改？").assertCountEquals(0)
        pressSystemBack()
        composeRule.waitForIdle()
        assertEquals(3, backCount.get())
        composeRule.onAllNodesWithText("放弃未保存的修改？").assertCountEquals(0)
    }
}
