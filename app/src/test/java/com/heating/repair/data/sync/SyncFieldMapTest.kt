package com.heating.repair.data.sync

import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.model.TicketStatus
import com.heating.repair.model.VisitResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 同步字段映射：三方合并依赖 toFieldMap 覆盖所有需要同步的字段，
 * 漏字段会导致「上门时间 / 处理结果」在冲突合并时被清空。
 */
class SyncFieldMapTest {

    private val ticket = TicketEntity(
        id = "t1",
        community = "红玉小区",
        building = "18号楼",
        unit = "1单元",
        room = "102",
        owner = "张三",
        phone = "13800000000",
        content = "暖气不热",
        status = TicketStatus.DONE,
        contactNote = "白天不在家",
        assignee = "李师傅",
        visitAt = 1_800_000_000_000L,
        resultType = VisitResult.FILTER_BLOCKED,
        resultNote = "滤网已清洗"
    )

    @Test
    fun `toFieldMap 覆盖同步字段`() {
        val map = ticket.toFieldMap()
        assertEquals("1800000000000", map["visitAt"])
        assertEquals("FILTER_BLOCKED", map["resultType"])
        assertEquals("滤网已清洗", map["resultNote"])
    }

    @Test
    fun `toFieldMap 包含全部合并字段`() {
        val map = ticket.toFieldMap()
        val expected = listOf(
            "community", "building", "unit", "room", "owner", "phone", "phone2",
            "content", "status", "contactNote", "assignee",
            "visitAt", "resultType", "resultNote", "deletedAt"
        )
        expected.forEach { assertTrue("缺少字段 $it", map.containsKey(it)) }
    }

    @Test
    fun `toDto 与 toEntity 往返保留新字段`() {
        val dto = ticket.toDto()
        assertEquals("FILTER_BLOCKED", dto.resultType)
        assertEquals("1800000000000", dto.visitAt?.toString())
        assertEquals("滤网已清洗", dto.resultNote)

        val back = dto.toEntity(syncState = "SYNCED")
        assertEquals(VisitResult.FILTER_BLOCKED, back.resultType)
        assertEquals(1_800_000_000_000L, back.visitAt)
        assertEquals("滤网已清洗", back.resultNote)
    }

    @Test
    fun `未填写时映射为空串`() {
        val blank = ticket.copy(visitAt = null, resultType = null, resultNote = "")
        val map = blank.toFieldMap()
        assertEquals("", map["visitAt"])
        assertEquals("", map["resultType"])
        assertEquals("", map["resultNote"])
    }
}
