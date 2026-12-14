package com.heating.repair.export

import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.model.TicketSource
import com.heating.repair.util.TimeFormat

/**
 * CSV 导出：UTF-8 + BOM，Excel / WPS 双击打开中文不乱码。
 * 字段顺序与现场习惯一致：地址在前，联系人在中，状态时间在后。
 */
object CsvExporter {

    private val HEADERS = listOf(
        "工单号", "小区", "楼栋", "单元", "房号", "业主", "电话", "备用电话",
        "故障描述", "状态", "处理结果", "维修人", "联系备注", "来源",
        "上门时间", "创建时间", "更新时间", "完成时间"
    )

    fun build(tickets: List<TicketEntity>): String {
        val builder = StringBuilder()
        builder.append('\uFEFF') // BOM，Excel 识别 UTF-8 的关键
        builder.append(HEADERS.joinToString(",")).append("\r\n")
        for (ticket in tickets) {
            val row = listOf(
                ticket.id,
                ticket.community,
                ticket.building,
                ticket.unit,
                ticket.room,
                ticket.owner,
                ticket.phone,
                ticket.phone2,
                ticket.content,
                ticket.status.label,
                ticket.resultText,
                ticket.assignee,
                ticket.contactNote,
                TicketSource.fromName(ticket.source).label,
                TimeFormat.csv(ticket.visitAt),
                TimeFormat.csv(ticket.createdAt),
                TimeFormat.csv(ticket.updatedAt),
                TimeFormat.csv(ticket.completedAt)
            )
            builder.append(row.joinToString(",") { escape(it) }).append("\r\n")
        }
        return builder.toString()
    }

    private fun escape(value: String): String {
        val text = value.replace("\r\n", " ").replace('\n', ' ').replace('\r', ' ')
        return if (text.contains(',') || text.contains('"') || text.contains('\n')) {
            "\"" + text.replace("\"", "\"\"") + "\""
        } else {
            text
        }
    }
}
