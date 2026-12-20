package com.heating.repair.ui.imports

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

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

    private fun isImeVisible(): Boolean {
        var visible = false
        composeRule.activityRule.scenario.onActivity { activity ->
            val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)
            visible = insets?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        return visible
    }

    /** 用系统返回键收起软键盘（键盘可见时第一次返回只收键盘，不触发页面逻辑），等待键盘真正隐藏 */
    private fun hideKeyboardIfShownByBack() {
        // performTextInput 只让输入框获得焦点；系统软键盘要过一小会儿才真正显示。
        // 先等它显示出来再发返回键，否则返回可能被「正在弹出 IME」的返回动画吞掉。
        runCatching { composeRule.waitUntil(timeoutMillis = 3_000) { isImeVisible() } }
        composeRule.waitForIdle()
        if (!isImeVisible()) return
        pressSystemBack()
        composeRule.waitUntil(timeoutMillis = 5_000) { !isImeVisible() }
        // 键盘隐藏后窗口焦点要过一会儿才回到 Activity；等焦点回来再继续发返回键，避免按键被丢
        composeRule.waitUntil(timeoutMillis = 5_000) {
            var focused = false
            composeRule.activityRule.scenario.onActivity { activity -> focused = activity.hasWindowFocus() }
            focused
        }
        composeRule.waitForIdle()
        // 等 IME 收起动画结束，避免紧接着的返回键被 IME 返回动画吞掉
        Thread.sleep(400)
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
        hideKeyboardIfShownByBack()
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
        hideKeyboardIfShownByBack()
        composeRule.onAllNodesWithText("放弃未保存的修改？").assertCountEquals(0)
        pressSystemBack()
        composeRule.waitForIdle()
        assertEquals(3, backCount.get())
        composeRule.onAllNodesWithText("放弃未保存的修改？").assertCountEquals(0)
    }

    @Test
    fun saveIconButton_nextToParse_isDisabledUntilParsed_thenSavesTicket() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = TicketRepository(
            ticketDao = database.ticketDao(),
            historyDao = database.historyDao(),
            deviceId = "ui-test-device"
        )
        viewModel = ImportViewModel(repository, SettingsRepository(context), fromShare = false)
        val savedCount = AtomicInteger(0)
        composeRule.setContent {
            MaterialTheme {
                TicketImportScreen(
                    initialText = "",
                    fromShare = false,
                    onBack = {},
                    onSaved = { savedCount.incrementAndGet() },
                    viewModelOverride = viewModel
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText("粘贴报修").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("import_text_input").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithTag("import_save_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()

        // 保存图标按钮：解析按钮后面、同一行；图标有「保存工单」无障碍描述；未解析时禁用
        composeRule.onNodeWithContentDescription("保存工单").assertExists()
        composeRule.onNodeWithTag("import_save_button").assertIsNotEnabled()
        val parse = composeRule.onNodeWithTag("import_parse_button").fetchSemanticsNode().boundsInRoot
        val save = composeRule.onNodeWithTag("import_save_button").fetchSemanticsNode().boundsInRoot
        assertTrue("保存按钮应在解析按钮右侧：parse.right=${parse.right} save.left=${save.left}", save.left >= parse.right)
        assertTrue("保存按钮应与解析按钮同一行：parse.top=${parse.top} save.top=${save.top}", abs(parse.top - save.top) <= 2f)

        // 输入文本但还没解析 → 仍禁用
        composeRule.onNodeWithTag("import_text_input")
            .performTextInput("长空小区 3-1-301室，小卧室暖气不通，上暖下冰，19992659801")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("import_save_button").assertIsNotEnabled()

        // 点解析 → 解析出 1 条草稿（默认勾选）→ 保存图标按钮启用
        composeRule.onNodeWithTag("import_parse_button").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) { viewModel.drafts.size == 1 && !viewModel.parsing }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("import_save_button").assertIsEnabled()

        // 软键盘弹出时：底部「保存 N 条工单」栏隐藏（避免它被键盘盖住却仍占 Scaffold 底部高度，
        // 在键盘上方留下一条空白带）；解析按钮旁的保存图标仍可用
        composeRule.waitUntil(timeoutMillis = 3_000) { isImeVisible() }
        composeRule.waitForIdle()
        composeRule.onAllNodesWithText("保存 1 条工单").assertCountEquals(0)
        composeRule.onNodeWithTag("import_save_button").assertIsEnabled()
        // 收起键盘后底部保存栏回来
        hideKeyboardIfShownByBack()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText("保存 1 条工单").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("保存 1 条工单").assertExists()

        // 点保存图标按钮 → 与底部保存按钮同一保存逻辑：写入数据库并回调 onSaved
        composeRule.onNodeWithTag("import_save_button").performClick()
        composeRule.waitUntil(timeoutMillis = 10_000) { savedCount.get() == 1 }
        assertEquals(1, savedCount.get())
        val stored = runBlocking { database.ticketDao().findAllActive() }
        assertEquals("应通过保存图标按钮保存 1 条工单", 1, stored.size)
        assertEquals("长空小区", stored.first().community)
        assertEquals("301", stored.first().room)
    }
}
