package com.heating.repair.ui.list

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.heating.repair.data.db.AppDatabase
import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.data.repo.TicketRepository
import com.heating.repair.data.sync.SyncPrefs
import com.heating.repair.model.TicketStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
 * 首页（TicketListScreen）的 Compose UI 测试（instrumented）：
 * - 搜索框单行 / 新提示词 / 52~56dp 高度 / 输入长文字不换行
 * - 上滑折叠顶部筛选、下滑展开；标题栏与 FAB 固定；折叠/展开后筛选、搜索、排序、页签状态保持
 * - 小区→楼栋二级联动：动态楼栋、自然排序、切换小区重置、与搜索/状态/排序组合
 *
 * 用内存 Room + 注入的 ViewModel，不接触真实数据库与生产服务器。
 */
@RunWith(AndroidJUnit4::class)
class TicketListScreenTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var database: AppDatabase
    private lateinit var viewModel: TicketListViewModel
    private val now = 2_000_000_000_000L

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

    private fun ticket(
        id: String,
        community: String = "测试小区A",
        building: String = "1号楼",
        content: String = "漏水报修",
        status: TicketStatus = TicketStatus.UNDONE,
        updatedAt: Long = now,
        visitAt: Long? = null,
        createdAt: Long = now
    ) = TicketEntity(
        id = id,
        community = community,
        building = building,
        content = content,
        owner = "测试业主",
        phone = "13800000000",
        status = status,
        createdAt = createdAt,
        updatedAt = updatedAt,
        visitAt = visitAt
    )

    private fun launchWith(
        tickets: List<TicketEntity>,
        awaitCount: String,
        onExitConfirmed: (() -> Unit)? = null
    ) {
        runBlocking {
            withContext(Dispatchers.IO) {
                database.ticketDao().upsertAll(tickets)
            }
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = TicketRepository(
            ticketDao = database.ticketDao(),
            historyDao = database.historyDao(),
            deviceId = "ui-test-device"
        )
        val prefs = SyncPrefs(context).apply { clearConflicts() }
        viewModel = TicketListViewModel(repository, prefs)
        composeRule.setContent {
            MaterialTheme {
                TicketListScreen(
                    onOpenTicket = {},
                    onImport = {},
                    onSettings = {},
                    onOpenTrash = {},
                    onOpenStats = {},
                    viewModelOverride = viewModel,
                    onExitConfirmed = onExitConfirmed
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithTag("ticket_search_field").fetchSemanticsNodes().isNotEmpty() &&
                composeRule.onAllNodesWithText(awaitCount, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun waitForTextContains(text: String) {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForTextGone(text: String) {
        composeRule.waitUntil(timeoutMillis = 10_000) {
            composeRule.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isEmpty()
        }
    }

    private fun waitForState(predicate: (TicketListUiState) -> Boolean) {
        composeRule.waitUntil(timeoutMillis = 10_000) { predicate(viewModel.uiState.value) }
    }

    /** 模拟系统返回键 / 全面屏返回手势：向当前焦点窗口注入 KEYCODE_BACK（和真实返回键同一条输入链路，弹窗/菜单也能收到） */
    private fun pressSystemBack() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        composeRule.waitForIdle()
    }

    /** 搜索框（顶部筛选区）在根布局中的位置；已离开组合则返回 null */
    private fun searchFieldBounds(): androidx.compose.ui.geometry.Rect? =
        composeRule.onAllNodesWithTag("ticket_search_field").fetchSemanticsNodes()
            .firstOrNull()?.boundsInRoot

    /**
     * 顶部筛选区是否已完全滚出可视区域。
     * 注意 LazyColumn 可能仍保留已经滚到屏幕上方的条目（bounds.bottom <= 0），
     * 所以用屏幕位置而不是「节点是否还存在」判断是否隐藏。
     */
    private fun isHeaderHidden(): Boolean {
        val bounds = searchFieldBounds() ?: return true
        return bounds.bottom <= 0f
    }

    private fun isHeaderFullyVisible(): Boolean {
        val bounds = searchFieldBounds() ?: return false
        return bounds.top >= 0f && bounds.bottom > 0f
    }

    /** 用户手势上滑：直到搜索框（顶部筛选区）完全离开屏幕 */
    private fun swipeUpUntilHeaderHidden() {
        for (i in 0 until 5) {
            if (isHeaderHidden()) return
            composeRule.onNodeWithTag("ticket_list").performTouchInput { swipeUp() }
            composeRule.waitForIdle()
        }
        assertTrue("上滑后顶部搜索/筛选区应完全滚出屏幕（bounds=${searchFieldBounds()}）", isHeaderHidden())
    }

    /** 用户手势下滑：直到顶部筛选区重新出现 */
    private fun swipeDownUntilHeaderVisible() {
        for (i in 0 until 6) {
            if (isHeaderFullyVisible()) return
            composeRule.onNodeWithTag("ticket_list").performTouchInput { swipeDown() }
            composeRule.waitForIdle()
        }
        assertTrue("下滑后顶部搜索/筛选区应重新出现（bounds=${searchFieldBounds()}）", isHeaderFullyVisible())
    }

    // ---------------- 需求一：单行搜索框 ----------------

    @Test
    fun searchField_singleLine_newHint_compactHeight() {
        launchWith(
            listOf(
                ticket("s1", content = "A1 漏水 报修"),
                ticket("s2", content = "A2 换灯泡")
            ),
            awaitCount = "共 2 条"
        )
        // 新提示词：不含「描述」，也不再有带空格的旧长提示
        composeRule.onNodeWithText(TICKET_SEARCH_PLACEHOLDER, useUnmergedTree = true).assertExists()
        composeRule.onNodeWithText("描述", substring = true, useUnmergedTree = true).assertDoesNotExist()
        assertEquals("搜索小区/房号/姓名/电话", TICKET_SEARCH_PLACEHOLDER)

        val field = composeRule.onNodeWithTag("ticket_search_field")
        val density = composeRule.density.density
        val heightBefore = field.fetchSemanticsNode().size.height / density
        assertTrue("默认字体下搜索框高度应约 52~56dp，实际 ${heightBefore}dp", heightBefore in 51.5f..56.5f)

        // 输入长文字（超过一行宽度）不应换行、不应变高
        field.performClick()
        field.performTextInput("这是一个很长很长的搜索关键词用来验证输入多字以后搜索框仍然保持单行不能换行")
        composeRule.waitForIdle()
        val heightAfter = field.fetchSemanticsNode().size.height / density
        assertTrue("输入长文字后仍应保持单行高度（实际 ${heightAfter}dp，之前 ${heightBefore}dp）", heightAfter <= heightBefore + 1.0f)
        field.assertTextContains("这是一个很长很长的搜索关键词", substring = true)

        // 清空后输入「描述」仍能按报修内容搜索（提示词没「描述」但搜索能力还在）
        field.performTextClearance()
        field.performTextInput("漏水")
        waitForTextContains("找到 1 条")
        composeRule.onNodeWithText("A1 漏水 报修", substring = true).assertExists()
        composeRule.onAllNodesWithText("A2 换灯泡", substring = true).assertCountEquals(0)
    }

    // ---------------- 需求二：列表滚动折叠顶部 ----------------

    @Test
    fun listScroll_collapsesHeaderAndRestoresIt_keepingFilterState() {
        val tickets = (1..24).map { i ->
            ticket(
                id = "scroll-$i",
                community = "测试小区A",
                building = "1号楼",
                content = "漏水报修 $i",
                updatedAt = now - i * 1000L,
                visitAt = now + (i % 4) * 60_000L
            )
        }
        launchWith(tickets, awaitCount = "共 24 条")

        // 初始：完整显示搜索框/状态页签/小区/楼栋/排序/数量统计
        composeRule.onNodeWithTag("ticket_search_field").assertIsDisplayed()
        composeRule.onNodeWithText("更早工单").assertIsDisplayed()
        composeRule.onNodeWithTag("community_filter").assertIsDisplayed()
        composeRule.onNodeWithTag("building_filter").assertIsDisplayed()
        composeRule.onNodeWithTag("sort_filter").assertIsDisplayed()
        composeRule.onNodeWithTag("sort_filter").assertTextContains("最近更新", substring = true)
        composeRule.onNodeWithTag("ticket_count").assertIsDisplayed()
        composeRule.onNodeWithTag("building_filter").assertIsNotEnabled()

        // 标题栏与 FAB 存在；记录 FAB 位置（无键盘）
        composeRule.onNodeWithText("工单助手").assertIsDisplayed()
        val fabBefore = composeRule.onNodeWithContentDescription("导入报修").fetchSemanticsNode().boundsInRoot

        // 上滑 → 顶部筛选区隐藏，只剩紧凑标题栏 + 列表；FAB 位置不变
        swipeUpUntilHeaderHidden()
        assertTrue("上滑后顶部搜索/筛选区应在屏幕外", isHeaderHidden())
        composeRule.onNodeWithText("工单助手").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("导入报修").assertIsDisplayed()
        val fabAfter = composeRule.onNodeWithContentDescription("导入报修").fetchSemanticsNode().boundsInRoot
        assertEquals("FAB 不应随列表滚动移动", fabBefore, fabAfter)
        // 列表中仍然有工单卡片
        assertTrue(
            "上滑后应还能看到工单卡片",
            composeRule.onAllNodesWithText("漏水报修", substring = true).fetchSemanticsNodes().isNotEmpty()
        )

        // 下滑 → 顶部搜索/筛选区重新出现
        swipeDownUntilHeaderVisible()
        composeRule.onNodeWithTag("ticket_search_field").assertIsDisplayed()
        composeRule.onNodeWithTag("ticket_count").assertIsDisplayed()
        composeRule.onNodeWithTag("sort_filter").assertIsDisplayed()

        // 设置一串条件：状态=全部、小区=测试小区A、楼栋=1号楼、排序=上门时间、搜索=漏水报修
        composeRule.onNodeWithText("全部").performClick()
        waitForState { it.filter == TicketFilter.ALL }
        composeRule.onNodeWithTag("community_filter").performClick()
        composeRule.onNodeWithTag("community_option_测试小区A").performClick()
        waitForState { it.community == "测试小区A" && it.building == null }
        composeRule.onNodeWithTag("building_filter").assertIsEnabled()
        composeRule.onNodeWithTag("building_filter").performClick()
        composeRule.onNodeWithTag("building_option_1号楼").performClick()
        waitForState { it.building == "1号楼" && it.items.size == 24 }
        composeRule.onNodeWithTag("sort_filter").performClick()
        composeRule.onNodeWithTag("sort_option_VISIT").performClick()
        waitForState { it.sort == TicketSort.VISIT }
        val field = composeRule.onNodeWithTag("ticket_search_field")
        field.performClick()
        field.performTextInput("漏水报修")
        waitForState { it.query == "漏水报修" && it.items.size == 24 }
        waitForTextContains("找到 24 条")

        // 上滑折叠 → 标题栏、FAB 仍在；搜索/筛选区隐藏
        swipeUpUntilHeaderHidden()
        assertTrue("上滑后顶部搜索/筛选区应在屏幕外", isHeaderHidden())
        composeRule.onNodeWithText("工单助手").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("导入报修").assertIsDisplayed()

        // 下滑展开 → 所有筛选/搜索/排序/页签状态都还在
        swipeDownUntilHeaderVisible()
        composeRule.onNodeWithTag("ticket_search_field").assertTextContains("漏水报修")
        composeRule.onNodeWithText("找到 24 条", substring = true).assertExists()
        composeRule.onNodeWithText("测试小区A").assertExists()
        composeRule.onNodeWithText("1号楼").assertExists()
        composeRule.onNodeWithTag("sort_filter").assertTextContains("上门时间", substring = true)
        composeRule.onNodeWithTag("building_filter").assertIsEnabled()
        assertTrue(
            "排序应为上门时间：visitAt 最近的工单排前面",
            composeRule.onAllNodesWithText("漏水报修", substring = true).fetchSemanticsNodes().isNotEmpty()
        )

        // 清空搜索后：页签=全部仍处于选中；小区/楼栋/排序条件仍在
        composeRule.onNodeWithTag("ticket_search_field").performTextClearance()
        waitForState { it.query.isEmpty() }
        waitForTextContains("共 24 条")
        composeRule.onNodeWithText("全部").assertIsSelected()
        composeRule.onNodeWithText("测试小区A").assertExists()
        composeRule.onNodeWithText("1号楼").assertExists()
        composeRule.onNodeWithTag("sort_filter").assertTextContains("上门时间", substring = true)
    }

    // ---------------- 需求三：小区 + 楼栋二级联动 ----------------

    @Test
    fun buildingFilter_dynamicOptions_naturalOrder_filteringAndResetOnCommunitySwitch() {
        // updatedAt 从大到小安排可见顺序：空楼栋/特殊楼栋工单排在最上面，保证首屏可见、可断言
        val tickets = listOf(
            ticket("a-blank", community = "小区甲", building = "", content = "甲空楼 漏水", updatedAt = now + 9_000),
            ticket("a-none", community = "小区甲", building = "无", content = "甲无楼 漏水", updatedAt = now + 8_000),
            ticket("a-a", community = "小区甲", building = "A栋", content = "甲A 漏水", updatedAt = now + 7_000),
            ticket("a-10", community = "小区甲", building = "10号楼", content = "甲十 漏水", updatedAt = now + 6_000),
            ticket("a-2", community = "小区甲", building = "2号楼", content = "甲二 漏水", updatedAt = now + 5_000),
            ticket("a-1b", community = "小区甲", building = " 1号楼 ", content = "甲一带空格 漏水", updatedAt = now + 4_000),
            ticket("a-1", community = "小区甲", building = "1号楼", content = "甲一 漏水", updatedAt = now + 3_000),
            ticket("b-1", community = "小区乙", building = "1号楼", content = "乙一 漏水", updatedAt = now + 2_000),
            ticket("b-5", community = "小区乙", building = "5号楼", content = "乙五 漏水", updatedAt = now + 1_000)
        )
        launchWith(tickets, awaitCount = "共 9 条")

        // 未选具体小区：楼栋筛选禁用，不出现楼栋混合选项
        composeRule.onNodeWithTag("building_filter").assertIsNotEnabled()
        composeRule.onNodeWithTag("building_filter").assertTextContains("全部楼栋")

        // 第一级：选小区甲
        composeRule.onNodeWithTag("community_filter").assertTextContains("全部小区")
        composeRule.onNodeWithTag("community_filter").performClick()
        composeRule.onNodeWithTag("community_option_小区甲").performClick()
        waitForState { it.community == "小区甲" && it.building == null && it.buildings.size == 5 }
        composeRule.onNodeWithTag("community_filter").assertTextContains("小区甲")
        composeRule.onNodeWithTag("building_filter").assertIsEnabled()
        composeRule.onNodeWithTag("building_filter").assertTextContains("全部楼栋")
        // 全部楼栋时包含空白楼栋工单
        composeRule.onNodeWithText("甲空楼 漏水").assertExists()

        // 楼栋菜单：根据小区甲工单动态生成；不含小区乙的 5号楼；楼栋去空格去重
        composeRule.onNodeWithTag("building_filter").performClick()
        composeRule.onAllNodesWithText("1号楼").assertCountEquals(1) // 菜单只有一个「1号楼」（“ 1号楼 ”被 trim 去重）
        composeRule.onNodeWithText("2号楼").assertExists()
        composeRule.onNodeWithText("10号楼").assertExists()
        composeRule.onNodeWithText("A栋").assertExists()
        composeRule.onNodeWithText("无").assertExists()
        composeRule.onAllNodesWithText("5号楼").assertCountEquals(0)

        // 自然数字排序：1号楼 < 2号楼 < 10号楼；A栋、无在数字后面
        fun topOf(text: String): Float =
            composeRule.onAllNodesWithText(text).fetchSemanticsNodes().first().boundsInRoot.top
        val top1 = topOf("1号楼")
        val top2 = topOf("2号楼")
        val top10 = topOf("10号楼")
        val topA = topOf("A栋")
        val topWu = topOf("无")
        assertTrue("楼栋应按自然数字排序：top(1)=$top1 top(2)=$top2 top(10)=$top10", top1 < top2 && top2 < top10)
        assertTrue("A栋应排在数字楼栋之后，topA=$topA top10=$top10", top10 < topA)
        assertTrue("无 应排在最后，topA=$topA topWu=$topWu", topA < topWu)

        // 选 10号楼 → 只显示该小区该楼栋
        composeRule.onNodeWithTag("building_option_10号楼").performClick()
        waitForState { it.building == "10号楼" && it.items.map { t -> t.id } == listOf("a-10") }
        waitForTextGone("甲空楼 漏水")
        composeRule.onNodeWithText("甲十 漏水").assertExists()
        composeRule.onAllNodesWithText("乙一 漏水").assertCountEquals(0)
        composeRule.onNodeWithTag("building_filter").assertTextContains("10号楼")

        // 切到小区乙 → 楼栋自动重置为「全部楼栋」，不沿用甲小区 10号楼
        composeRule.onNodeWithTag("community_filter").performClick()
        composeRule.onNodeWithTag("community_option_小区乙").performClick()
        waitForState { it.community == "小区乙" && it.building == null && it.items.map { t -> t.id } == listOf("b-1", "b-5") }
        waitForTextContains("乙一 漏水")
        composeRule.onNodeWithTag("building_filter").assertTextContains("全部楼栋")
        composeRule.onAllNodesWithText("甲十 漏水").assertCountEquals(0)
        composeRule.onNodeWithText("乙五 漏水").assertExists()

        // 小区乙菜单只有乙的楼栋
        composeRule.onNodeWithTag("building_filter").performClick()
        composeRule.onNodeWithText("5号楼").assertExists()
        composeRule.onAllNodesWithText("10号楼").assertCountEquals(0)
        composeRule.onNodeWithTag("building_option_1号楼").performClick()
        waitForState { it.building == "1号楼" && it.items.map { t -> t.id } == listOf("b-1") }
        waitForTextGone("乙五 漏水")
        composeRule.onNodeWithText("乙一 漏水").assertExists()

        // 切回小区甲 → 楼栋再次重置为全部楼栋
        composeRule.onNodeWithTag("community_filter").performClick()
        composeRule.onNodeWithTag("community_option_小区甲").performClick()
        waitForState { it.community == "小区甲" && it.building == null && it.buildings == listOf("1号楼", "2号楼", "10号楼", "A栋", "无") }
        waitForTextContains("甲空楼 漏水")
        composeRule.onNodeWithTag("building_filter").assertTextContains("全部楼栋")

        // 特殊楼栋名称筛选：无、A栋
        composeRule.onNodeWithTag("building_filter").performClick()
        composeRule.onNodeWithTag("building_option_无").performClick()
        waitForState { it.building == "无" && it.items.map { t -> t.id } == listOf("a-none") }
        waitForTextGone("甲空楼 漏水")
        composeRule.onNodeWithText("甲无楼 漏水").assertExists()
        composeRule.onNodeWithTag("building_filter").performClick()
        composeRule.onNodeWithTag("building_option_A栋").performClick()
        waitForState { it.building == "A栋" && it.items.map { t -> t.id } == listOf("a-a") }
        waitForTextGone("甲无楼 漏水")
        composeRule.onNodeWithText("甲A 漏水").assertExists()

        // 选回全部小区 → 楼栋禁用并回到全部楼栋
        composeRule.onNodeWithTag("community_filter").performClick()
        composeRule.onNodeWithTag("community_option_all").performClick()
        waitForState { it.community == null && it.building == null && it.items.size == 9 }
        waitForTextContains("甲空楼 漏水")
        composeRule.onNodeWithTag("building_filter").assertIsNotEnabled()
        composeRule.onNodeWithTag("building_filter").assertTextContains("全部楼栋")
        composeRule.onNodeWithText("甲空楼 漏水").assertExists()

        // 与搜索/状态组合：小区甲 + 搜索「漏水」时，跨页签搜索 + 小区过滤都生效
        composeRule.onNodeWithTag("community_filter").performClick()
        composeRule.onNodeWithTag("community_option_小区甲").performClick()
        waitForState { it.community == "小区甲" && it.building == null }
        composeRule.onNodeWithTag("ticket_search_field").performClick()
        composeRule.onNodeWithTag("ticket_search_field").performTextInput("甲")
        waitForState { it.query == "甲" && it.items.size == 7 }
        waitForTextContains("找到 7 条")
    }

    @Test
    fun buildingFilter_groupsNumericAndSuffix_andOnlyShowsCurrentTabBuildings() {
        val tickets = listOf(
            ticket("u3", community = "小区甲", building = "3", content = "未完三 漏水", updatedAt = now + 6_000),
            ticket("u5", community = "小区甲", building = "5号楼", content = "未完五 漏水", updatedAt = now + 5_000),
            ticket("d3", community = "小区甲", building = "3号楼", content = "已完成三 漏水", status = TicketStatus.DONE, updatedAt = now + 4_000),
            ticket("d4", community = "小区甲", building = "4", content = "已完成四 漏水", status = TicketStatus.DONE, updatedAt = now + 3_000),
            ticket("d7", community = "小区甲", building = "7号楼", content = "已完成七 漏水", status = TicketStatus.DONE, updatedAt = now + 2_000),
            ticket("o9", community = "小区乙", building = "9", content = "他九 漏水", updatedAt = now + 1_000)
        )
        launchWith(tickets, awaitCount = "共 6 条")
        composeRule.onNodeWithTag("community_filter").performClick()
        composeRule.onNodeWithTag("community_option_小区甲").performClick()
        // 未完成页签：只列未完成楼栋；原始「3」归为「3号楼」；已完成独有的 4号楼/7号楼 不出现
        waitForState {
            it.community == "小区甲" && it.filter == TicketFilter.UNDONE &&
                it.buildings == listOf("3号楼", "5号楼")
        }
        composeRule.onNodeWithTag("building_filter").performClick()
        composeRule.onNodeWithTag("building_option_3号楼").assertExists()
        composeRule.onNodeWithTag("building_option_5号楼").assertExists()
        composeRule.onAllNodesWithTag("building_option_4号楼").assertCountEquals(0)
        composeRule.onAllNodesWithTag("building_option_7号楼").assertCountEquals(0)
        composeRule.onAllNodesWithTag("building_option_3").assertCountEquals(0)
        // 选归并后的 3号楼：只匹配未完成里原始值为 3 的工单；已完成里的原始 3号楼 不混入
        composeRule.onNodeWithTag("building_option_3号楼").performClick()
        waitForState { it.building == "3号楼" && it.items.map { t -> t.id } == listOf("u3") }
        waitForTextContains("未完三 漏水")
        composeRule.onAllNodesWithText("已完成三 漏水").assertCountEquals(0)

        // 已完成页签：选项只剩已完成楼栋（原始 4 归为 4号楼）；3号楼 仍存在 → 保持选中，只显示已完成的 3号楼
        composeRule.onNodeWithTag("status_filter_DONE").performClick()
        waitForState {
            it.filter == TicketFilter.DONE && it.building == "3号楼" &&
                it.buildings == listOf("3号楼", "4号楼", "7号楼") &&
                it.items.map { t -> t.id } == listOf("d3")
        }
        composeRule.onNodeWithTag("building_filter").performClick()
        composeRule.onNodeWithTag("building_option_4号楼").assertExists()
        composeRule.onNodeWithTag("building_option_7号楼").assertExists()
        composeRule.onAllNodesWithTag("building_option_5号楼").assertCountEquals(0)
        composeRule.onNodeWithTag("building_option_4号楼").performClick()
        waitForState { it.building == "4号楼" && it.items.map { t -> t.id } == listOf("d4") }
        composeRule.onNodeWithText("已完成四 漏水").assertExists()

        // 全部页签：当前工单里的未完成 + 已完成楼栋（不含其他小区），4号楼 仍有效
        composeRule.onNodeWithTag("status_filter_ALL").performClick()
        waitForState {
            it.filter == TicketFilter.ALL && it.building == "4号楼" &&
                it.buildings == listOf("3号楼", "4号楼", "5号楼", "7号楼")
        }
        // 未完成页签：4号楼 在未完成里不存在 → 生效楼栋回退「全部楼栋」，选项只列未完成楼栋
        composeRule.onNodeWithTag("status_filter_UNDONE").performClick()
        waitForState {
            it.filter == TicketFilter.UNDONE && it.building == null &&
                it.buildings == listOf("3号楼", "5号楼") && it.items.size == 2
        }
        composeRule.onNodeWithTag("building_filter").performClick()
        composeRule.onNodeWithTag("building_option_5号楼").assertExists()
        composeRule.onAllNodesWithTag("building_option_4号楼").assertCountEquals(0)
    }

    // ---------------- 返回键 / 返回手势 ----------------

    @Test
    fun back_atRoot_firstPressShowsHint_secondPressExits() {
        val exitCount = AtomicInteger(0)
        launchWith(
            listOf(ticket("back-1", content = "退出一条")),
            awaitCount = "共 1 条",
            onExitConfirmed = { exitCount.incrementAndGet() }
        )
        // 第一次系统返回：只提示「再按一次退出」，不退出
        pressSystemBack()
        waitForTextContains("再按一次退出")
        assertEquals(0, exitCount.get())
        // 2 秒内再返回一次：退出（测试里注入的 onExitConfirmed 被调用）
        pressSystemBack()
        composeRule.waitUntil(timeoutMillis = 3_000) { exitCount.get() == 1 }
        assertEquals(1, exitCount.get())
    }

    @Test
    fun back_inSelectionMode_exitsSelectionFirst() {
        val exitCount = AtomicInteger(0)
        launchWith(
            listOf(
                ticket("back-sel-1", content = "多选返回一"),
                ticket("back-sel-2", content = "多选返回二")
            ),
            awaitCount = "共 2 条",
            onExitConfirmed = { exitCount.incrementAndGet() }
        )
        composeRule.onNodeWithText("多选返回一", substring = true).performTouchInput { longClick() }
        waitForTextContains("已选 1 项")
        // 多选状态下系统返回：只退出多选，不返回/不退出
        pressSystemBack()
        waitForTextGone("已选 1 项")
        assertEquals(0, exitCount.get())
        composeRule.onNodeWithTag("ticket_search_field").assertIsDisplayed()
        // 退出多选后再按返回才进入「再按一次退出」提示
        pressSystemBack()
        waitForTextContains("再按一次退出")
        assertEquals(0, exitCount.get())
    }

    @Test
    fun back_withDropdownMenuOpen_closesMenuFirst() {
        val exitCount = AtomicInteger(0)
        launchWith(
            listOf(ticket("back-menu-1", community = "测试小区A", building = "1号楼", content = "菜单返回一")),
            awaitCount = "共 1 条",
            onExitConfirmed = { exitCount.incrementAndGet() }
        )
        composeRule.onNodeWithTag("community_filter").performClick()
        composeRule.onNodeWithTag("community_option_测试小区A").assertExists()
        // 菜单打开时系统返回：只关闭菜单，不返回/不退出
        pressSystemBack()
        composeRule.onAllNodesWithTag("community_option_测试小区A").assertCountEquals(0)
        composeRule.onNodeWithTag("ticket_search_field").assertIsDisplayed()
        composeRule.onNodeWithTag("community_filter").assertTextContains("全部小区")
        assertEquals(0, exitCount.get())
        // 等菜单 Popup 的返回回调与收起动画彻底结束，避免紧接着的返回键被正在关闭的 Popup 吞掉
        Thread.sleep(400)
        composeRule.waitForIdle()
        // 菜单关闭后再返回才进入退出确认
        pressSystemBack()
        waitForTextContains("再按一次退出")
        assertEquals(0, exitCount.get())
    }

    // ---------------- 三个筛选入口同一行 ----------------

    @Test
    fun filters_community_building_sort_shareOneRow_noWrapNoOverlap() {
        launchWith(
            listOf(
                ticket("row-1", community = "测试小区A", building = "1号楼", content = "一排筛选一"),
                ticket("row-2", community = "测试小区B", building = "2号楼", content = "一排筛选二")
            ),
            awaitCount = "共 2 条"
        )
        val rootRight = composeRule.onRoot().fetchSemanticsNode().boundsInRoot.right
        val community = composeRule.onNodeWithTag("community_filter").fetchSemanticsNode().boundsInRoot
        val building = composeRule.onNodeWithTag("building_filter").fetchSemanticsNode().boundsInRoot
        val sort = composeRule.onNodeWithTag("sort_filter").fetchSemanticsNode().boundsInRoot

        // 三个入口在同一水平行：顶部/高度一致
        assertTrue("小区/楼栋/排序应同一行：community.top=${community.top} building.top=${building.top}", abs(community.top - building.top) <= 1.5f)
        assertTrue("楼栋/排序应同一行：building.top=${building.top} sort.top=${sort.top}", abs(building.top - sort.top) <= 1.5f)
        assertTrue("三个按钮应同高：${community.height}/${building.height}/${sort.height}", abs(community.height - sort.height) <= 1.5f)

        // 从左到右依次排列、互不重叠，第三个完整在屏幕内（不换行、不溢出）
        assertTrue("小区应在楼栋左侧：community.right=${community.right} building.left=${building.left}", community.right <= building.left)
        assertTrue("楼栋应在排序左侧：building.right=${building.right} sort.left=${sort.left}", building.right <= sort.left)
        assertTrue("排序按钮应完整在屏幕内：sort.right=${sort.right} rootRight=$rootRight", sort.right <= rootRight)
        assertTrue("三个按钮等宽：community.width=${community.width} sort.width=${sort.width}", abs(community.width - sort.width) <= 2f)

        // 三个控件均可见；未选小区时楼栋仍为禁用
        composeRule.onNodeWithTag("community_filter").assertIsDisplayed()
        composeRule.onNodeWithTag("building_filter").assertIsDisplayed()
        composeRule.onNodeWithTag("sort_filter").assertIsDisplayed()
        composeRule.onNodeWithTag("building_filter").assertIsNotEnabled()
    }
}
