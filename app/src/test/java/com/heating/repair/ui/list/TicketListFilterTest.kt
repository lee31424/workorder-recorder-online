package com.heating.repair.ui.list

import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.model.TicketStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首页筛选纯逻辑单测：
 * - 小区→楼栋动态选项、自然排序、空/特殊楼栋
 * - 小区切换重置楼栋
 * - 楼栋与搜索/页签/排序组合
 * - 搜索提示词改动不影响报修内容搜索
 */
class TicketListFilterTest {

    private val cutoff = 1_000_000L
    private val now = 2_000_000L

    private fun ticket(
        id: String,
        community: String = "桃李春风",
        building: String = "",
        content: String = "",
        owner: String = "",
        phone: String = "",
        status: TicketStatus = TicketStatus.UNDONE,
        createdAt: Long = now,
        updatedAt: Long = createdAt,
        visitAt: Long? = null
    ) = TicketEntity(
        id = id,
        community = community,
        building = building,
        content = content,
        owner = owner,
        phone = phone,
        status = status,
        createdAt = createdAt,
        updatedAt = updatedAt,
        visitAt = visitAt
    )

    // ---------- 楼栋选项 ----------

    @Test
    fun `不同小区各自返回自己的楼栋列表`() {
        val all = listOf(
            ticket("a", community = "桃李春风", building = "10号楼"),
            ticket("b", community = "桃李春风", building = "2号楼"),
            ticket("c", community = "桃李春风", building = "1号楼"),
            ticket("d", community = "桃李春风", building = "3号楼"),
            ticket("e", community = "春风里", building = "5号楼"),
            ticket("f", community = "春风里", building = "7栋"),
            ticket("g", community = "", building = "9号楼")
        )
        assertEquals(listOf("1号楼", "2号楼", "3号楼", "10号楼"), buildingsOf(all, "桃李春风"))
        assertEquals(listOf("5号楼", "7栋"), buildingsOf(all, "春风里"))
        assertTrue("未选具体小区不返回任何楼栋", buildingsOf(all, null).isEmpty())
        assertTrue("不存在/无工单的小区楼栋为空", buildingsOf(all, "不存在的小区").isEmpty())
    }

    @Test
    fun `楼栋自然排序 1 2 3 10 而不是字符串字典序`() {
        val names = listOf("10号楼", "2号楼", "1号楼", "3号楼")
        val sorted = names.sortedWith(BuildingNameOrder)
        assertEquals(listOf("1号楼", "2号楼", "3号楼", "10号楼"), sorted)
        // 字符串字典序确实是 1、10、2、3；确认不是这种结果
        assertTrue(names.sorted() != sorted)
    }

    @Test
    fun `楼栋自然排序兼容非纯数字 特殊命名 空白和全角数字`() {
        val names = listOf(
            "10号楼", "2号楼", "1号楼", "3号楼",
            "A栋", "B栋", "3单元", "1、2号楼", "无", "  01号楼  ", "１２栋"
        )
        val sorted = names.map { it.trim() }.sortedWith(BuildingNameOrder)
        assertEquals(
            listOf("1、2号楼", "01号楼", "1号楼", "2号楼", "3单元", "3号楼", "10号楼", "１２栋", "A栋", "B栋", "无"),
            sorted
        )
        // 比较器自洽：排序结果再排序不变
        assertEquals(sorted, sorted.sortedWith(BuildingNameOrder))
    }

    @Test
    fun `空楼栋和纯空格不进入楼栋选项 也不导致崩溃`() {
        val all = listOf(
            ticket("a", building = "1号楼"),
            ticket("b", building = ""),
            ticket("c", building = "   "),
            ticket("d", building = " 1号楼 "),
            ticket("e", building = "2号楼")
        )
        assertEquals(listOf("1号楼", "2号楼"), buildingsOf(all, "桃李春风"))
        // 选择 1号楼 时，空白楼栋不匹配；" 1号楼 "（带空格）能匹配
        val filtered = filterAndSortTickets(
            all,
            TicketListCriteria(filter = TicketFilter.ALL, community = "桃李春风", building = "1号楼"),
            cutoff
        )
        assertEquals(setOf("a", "d"), filtered.items.map { it.id }.toSet())
        // 全部楼栋（null）时空白楼栋的工单仍然显示
        val allBuildings = filterAndSortTickets(
            all,
            TicketListCriteria(filter = TicketFilter.ALL, community = "桃李春风"),
            cutoff
        )
        assertEquals(5, allBuildings.items.size)
        assertNull(allBuildings.building)
    }

    @Test
    fun `特殊楼栋名称可以作为楼栋筛选条件`() {
        val all = listOf(
            ticket("a", building = "A栋"),
            ticket("b", building = "B栋"),
            ticket("c", building = "无"),
            ticket("d", building = "3单元"),
            ticket("e", building = "1、2号楼"),
            ticket("f", building = "")
        )
        assertEquals(listOf("1、2号楼", "3单元", "A栋", "B栋", "无"), buildingsOf(all, "桃李春风"))
        for (special in listOf("A栋", "无", "3单元", "1、2号楼")) {
            val res = filterAndSortTickets(
                all,
                TicketListCriteria(filter = TicketFilter.ALL, community = "桃李春风", building = special),
                cutoff
            )
            assertEquals("选择「$special」只应返回对应工单", 1, res.items.size)
            assertEquals(special, res.items.single().building)
        }
    }

    // ---------- 小区→楼栋联动状态 ----------

    @Test
    fun `切换小区自动重置楼栋筛选 搜索页签排序不受影响`() {
        val state = TicketListFilterState()
        state.setQuery("漏水")
        state.setFilter(TicketFilter.ALL)
        state.setSort(TicketSort.VISIT)
        state.setCommunity("桃李春风")
        state.setBuilding("2号楼")
        assertEquals("2号楼", state.criteria.value.building)

        // 切换到另一个小区 → 楼栋重置为全部楼栋(null)，其它条件保持
        state.setCommunity("春风里")
        val afterSwitch = state.criteria.value
        assertNull("切换小区后楼栋必须重置为全部楼栋", afterSwitch.building)
        assertEquals("春风里", afterSwitch.community)
        assertEquals("漏水", afterSwitch.query)
        assertEquals(TicketFilter.ALL, afterSwitch.filter)
        assertEquals(TicketSort.VISIT, afterSwitch.sort)

        // 再次切回也重置
        state.setBuilding("5号楼")
        state.setCommunity("桃李春风")
        assertNull(state.criteria.value.building)
    }

    @Test
    fun `未选具体小区时不能选楼栋 清空小区会清空楼栋`() {
        val state = TicketListFilterState()
        assertNull(state.criteria.value.community)
        state.setBuilding("1号楼")
        assertNull("没有小区时楼栋选择被忽略", state.criteria.value.building)

        state.setCommunity("桃李春风")
        state.setBuilding("1号楼")
        assertEquals("1号楼", state.criteria.value.building)
        state.setCommunity(null)
        assertNull("切回全部小区后楼栋清空", state.criteria.value.building)
        assertNull(state.criteria.value.community)
    }

    @Test
    fun `重复选择同一小区不重置已经选好的楼栋`() {
        val state = TicketListFilterState()
        state.setCommunity("桃李春风")
        state.setBuilding("3号楼")
        state.setCommunity("桃李春风")
        assertEquals("3号楼", state.criteria.value.building)
    }

    @Test
    fun `折叠展开读取条件不变 所有条件同时保留`() {
        val state = TicketListFilterState()
        state.setQuery("张")
        state.setFilter(TicketFilter.DONE)
        state.setCommunity("桃李春风")
        state.setBuilding("10号楼")
        state.setSort(TicketSort.VISIT)
        val snapshot = state.criteria.value
        repeat(10) {
            // 模拟反复折叠/展开、列表反复刷新：条件只读，不因读取而改变
            assertEquals(snapshot, state.criteria.value)
        }
        assertEquals(
            TicketListCriteria(
                filter = TicketFilter.DONE,
                query = "张",
                community = "桃李春风",
                building = "10号楼",
                sort = TicketSort.VISIT
            ),
            state.criteria.value
        )
    }

    // ---------- 楼栋与搜索/页签/排序组合 ----------

    private fun sampleAll() = listOf(
        ticket("a1", building = "1号楼", content = "水管漏水", owner = "张三", updatedAt = 100),
        ticket("a2", building = "1号楼", content = "换灯泡", status = TicketStatus.DONE, updatedAt = 300, visitAt = 5000),
        ticket("a3", building = "2号楼", content = "水管漏水", updatedAt = 200, visitAt = 1000),
        ticket("a4", building = "1号楼", content = "旧单 水管漏水", createdAt = cutoff - 1000, updatedAt = 400, visitAt = 3000),
        ticket("a5", building = "1号楼", content = "电梯异响", updatedAt = 50),
        ticket("b1", community = "春风里", building = "1号楼", content = "水管漏水", updatedAt = 500)
    )

    @Test
    fun `楼栋筛选只显示该小区该楼栋 不混入其它小区同名楼栋`() {
        val res = filterAndSortTickets(
            sampleAll(),
            TicketListCriteria(filter = TicketFilter.ALL, community = "桃李春风", building = "1号楼"),
            cutoff
        )
        // a2 已完成、a1/a5 未完成、a4 更早工单：ALL 页签只含当前、非更早
        assertEquals(listOf("a2", "a1", "a5"), res.items.map { it.id })
        assertFalse(res.items.any { it.community == "春风里" })
        assertEquals(listOf("1号楼", "2号楼"), res.buildings)
        assertEquals("1号楼", res.building)
    }

    @Test
    fun `楼栋与未完成 已完成 全部 更早工单分别组合`() {
        val base = TicketListCriteria(community = "桃李春风", building = "1号楼")
        assertEquals(
            listOf("a1", "a5"),
            filterAndSortTickets(sampleAll(), base.copy(filter = TicketFilter.UNDONE), cutoff).items.map { it.id }
        )
        assertEquals(
            listOf("a2"),
            filterAndSortTickets(sampleAll(), base.copy(filter = TicketFilter.DONE), cutoff).items.map { it.id }
        )
        assertEquals(
            listOf("a2", "a1", "a5"),
            filterAndSortTickets(sampleAll(), base.copy(filter = TicketFilter.ALL), cutoff).items.map { it.id }
        )
        assertEquals(
            listOf("a4"),
            filterAndSortTickets(sampleAll(), base.copy(filter = TicketFilter.ARCHIVE), cutoff).items.map { it.id }
        )
    }

    @Test
    fun `楼栋与搜索组合 搜索仍跨页签并匹配报修内容`() {
        val res = filterAndSortTickets(
            sampleAll(),
            TicketListCriteria(query = "水管", community = "桃李春风", building = "1号楼"),
            cutoff
        )
        // 搜索跨页签：a4 是更早工单也参与匹配；2号楼/春风里的同关键词被楼栋+小区过滤掉
        assertEquals(listOf("a4", "a1"), res.items.map { it.id })

        // 搜索时仍沿用既有「跨页签」行为：即使当前页签是已完成，搜索也覆盖全部工单
        val doneTabWithSearch = filterAndSortTickets(
            sampleAll(),
            TicketListCriteria(filter = TicketFilter.DONE, query = "水管", community = "桃李春风", building = "1号楼"),
            cutoff
        )
        assertEquals(listOf("a4", "a1"), doneTabWithSearch.items.map { it.id })
    }

    @Test
    fun `楼栋与排序组合 上门时间升序且未填写排最后`() {
        val visit = filterAndSortTickets(
            sampleAll(),
            TicketListCriteria(
                filter = TicketFilter.ALL, community = "桃李春风", building = "1号楼",
                sort = TicketSort.VISIT
            ),
            cutoff
        ).items
        assertEquals("a2", visit.first().id) // visitAt=5000
        assertEquals(listOf("a2", "a1", "a5"), visit.map { it.id })
        assertNull(visit[1].visitAt)
        assertNull(visit[2].visitAt)

        val allThree = filterAndSortTickets(
            sampleAll(),
            TicketListCriteria(
                query = "水管", community = "桃李春风", building = "1号楼", sort = TicketSort.VISIT
            ),
            cutoff
        ).items
        assertEquals(listOf("a4", "a1"), allThree.map { it.id }) // a4 visitAt=3000 在 a1(null) 之前

        val updated = filterAndSortTickets(
            sampleAll(),
            TicketListCriteria(
                filter = TicketFilter.ALL, community = "桃李春风", building = "1号楼",
                sort = TicketSort.UPDATED
            ),
            cutoff
        ).items
        assertEquals(listOf("a2", "a1", "a5"), updated.map { it.id })
    }

    @Test
    fun `楼栋计数与未筛选时的统计规则一致`() {
        val res = filterAndSortTickets(
            sampleAll(),
            TicketListCriteria(filter = TicketFilter.DONE, community = "桃李春风", building = "1号楼"),
            cutoff
        )
        // 计数是全局的（不随页签/搜索/楼栋变化）：当前 5 条、未完成 4 条、更早 1 条
        assertEquals(5, res.activeTotal)
        assertEquals(4, res.undoneCount)
        assertEquals(1, res.archiveCount)
    }

    @Test
    fun `所选楼栋已不存在时回退全部楼栋而不是永远空列表`() {
        val res = filterAndSortTickets(
            sampleAll(),
            TicketListCriteria(filter = TicketFilter.ALL, community = "桃李春风", building = "已拆除的99号楼"),
            cutoff
        )
        assertNull(res.building)
        assertEquals(listOf("a2", "a3", "a1", "a5"), res.items.map { it.id })
    }

    // ---------- 楼栋号归类：纯数字与「x号楼」归为 x号楼 ----------

    @Test
    fun `纯数字与带号楼后缀的楼栋归为同一类 统一显示为x号楼`() {
        val all = listOf(
            ticket("a", building = "3"),
            ticket("b", building = "3号楼"),
            ticket("c", building = "03号楼"),
            ticket("d", building = "３"),
            ticket("e", building = "5"),
            ticket("f", building = "5号楼"),
            ticket("g", building = "7栋"),
            ticket("h", building = "3单元"),
            ticket("i", building = "1、2号楼"),
            ticket("j", building = "  ")
        )
        assertEquals(
            listOf("1、2号楼", "3单元", "3号楼", "5号楼", "7栋"),
            buildingsOf(all, "桃李春风")
        )
        assertEquals("3号楼", canonicalBuildingName("3"))
        assertEquals("3号楼", canonicalBuildingName("03号楼"))
        assertEquals("3号楼", canonicalBuildingName(" 03 号楼 "))
        assertEquals("3号楼", canonicalBuildingName("３号楼"))
        assertEquals("5号楼", canonicalBuildingName("５"))
        assertEquals("7栋", canonicalBuildingName(" 7栋 "))
        assertEquals("", canonicalBuildingName("  "))

        // 选择「3号楼」/「3」/「03号楼」都匹配原始值为 3、3号楼、03号楼、３ 的工单
        for (selected in listOf("3号楼", "3", "03号楼", "３")) {
            val res = filterAndSortTickets(
                all,
                TicketListCriteria(filter = TicketFilter.ALL, community = "桃李春风", building = selected),
                cutoff
            )
            assertEquals("选择「$selected」", "3号楼", res.building)
            assertEquals("选择「$selected」", setOf("a", "b", "c", "d"), res.items.map { it.id }.toSet())
        }
    }

    private fun statusPoolSample() = listOf(
        ticket("u3", community = "金色外滩", building = "3", status = TicketStatus.UNDONE, content = "未三"),
        ticket("u3b", community = "金色外滩", building = "3号楼", status = TicketStatus.UNDONE, content = "未三b"),
        ticket("u5", community = "金色外滩", building = "5", status = TicketStatus.UNDONE, content = "未五"),
        ticket("d5", community = "金色外滩", building = "5号楼", status = TicketStatus.DONE, content = "完五"),
        ticket("d4", community = "金色外滩", building = "4", status = TicketStatus.DONE, content = "完四"),
        ticket("d4b", community = "金色外滩", building = "4号楼", status = TicketStatus.DONE, content = "完四b"),
        ticket("d7", community = "金色外滩", building = "7号楼", status = TicketStatus.DONE, content = "完七"),
        ticket("a9", community = "金色外滩", building = "9号楼", status = TicketStatus.DONE, createdAt = cutoff - 100, content = "更早九"),
        ticket("o8", community = "其他小区", building = "8号楼", status = TicketStatus.UNDONE, content = "他八")
    )

    @Test
    fun `楼栋选项只包含当前页签的楼栋 未完成 已完成 全部 更早 各自独立`() {
        val all = statusPoolSample()
        fun options(filter: TicketFilter, query: String = "") = filterAndSortTickets(
            all,
            TicketListCriteria(filter = filter, query = query, community = "金色外滩"),
            cutoff
        ).buildings

        // 未完成：只有未完成工单里的楼栋（3 和 3号楼 合并为一类、5 归为 5号楼）
        assertEquals(listOf("3号楼", "5号楼"), options(TicketFilter.UNDONE))
        // 已完成：只有已完成工单里的楼栋（4/4号楼 合并；5号楼 只在已完成里）
        assertEquals(listOf("4号楼", "5号楼", "7号楼"), options(TicketFilter.DONE))
        // 全部（不含更早工单）：未完成 + 已完成的楼栋
        assertEquals(listOf("3号楼", "4号楼", "5号楼", "7号楼"), options(TicketFilter.ALL))
        // 更早工单：只有更早工单里的楼栋
        assertEquals(listOf("9号楼"), options(TicketFilter.ARCHIVE))
        // 搜索时跨全部工单（含更早）：选项也是整个搜索范围里该小区的楼栋
        assertEquals(listOf("3号楼", "4号楼", "5号楼", "7号楼", "9号楼"), options(TicketFilter.DONE, query = "九"))
    }

    @Test
    fun `按页签选楼栋时归类匹配且未完成与已完成各自只返回本页签工单`() {
        val all = statusPoolSample()
        val undone5 = filterAndSortTickets(
            all,
            TicketListCriteria(filter = TicketFilter.UNDONE, community = "金色外滩", building = "5号楼"),
            cutoff
        )
        assertEquals(listOf("u5"), undone5.items.map { it.id })
        assertEquals("5号楼", undone5.building)

        val done5 = filterAndSortTickets(
            all,
            TicketListCriteria(filter = TicketFilter.DONE, community = "金色外滩", building = "5号楼"),
            cutoff
        )
        assertEquals(listOf("d5"), done5.items.map { it.id })

        val done4 = filterAndSortTickets(
            all,
            TicketListCriteria(filter = TicketFilter.DONE, community = "金色外滩", building = "4"),
            cutoff
        )
        assertEquals(setOf("d4", "d4b"), done4.items.map { it.id }.toSet())
        assertEquals("4号楼", done4.building)

        // 未完成页签中选「7号楼」（只在已完成里有）→ 回到全部楼栋，不出现永远空列表
        val fallback = filterAndSortTickets(
            all,
            TicketListCriteria(filter = TicketFilter.UNDONE, community = "金色外滩", building = "7号楼"),
            cutoff
        )
        assertNull(fallback.building)
        assertEquals(setOf("u3", "u3b", "u5"), fallback.items.map { it.id }.toSet())
    }

    // ---------- 搜索提示词与搜索能力 ----------

    @Test
    fun `搜索提示词去掉描述 但是报修内容搜索仍然有效`() {
        assertEquals("搜索小区/房号/姓名/电话", TICKET_SEARCH_PLACEHOLDER)
        assertFalse(TICKET_SEARCH_PLACEHOLDER.contains("描述"))
        assertFalse(TICKET_SEARCH_PLACEHOLDER.contains(" / "))

        val t = ticket("x", building = "1号楼", content = "厨房水管漏水需要维修", owner = "张三", phone = "13800001234")
        assertTrue("按报修内容关键词搜索", ticketMatchesQuery(t, "漏水"))
        assertTrue(ticketMatchesQuery(t, "维修"))
        assertTrue(ticketMatchesQuery(t, "1号楼"))
        assertTrue(ticketMatchesQuery(t, "张三"))
        assertTrue(ticketMatchesQuery(t, "13800001234"))
        assertFalse(ticketMatchesQuery(t, "不存在的关键词"))

        val withDescription = ticket("y", content = "描述：地暖不热")
        assertTrue("内容里包含「描述」两个字时仍能按内容搜到", ticketMatchesQuery(withDescription, "描述"))
    }
}
