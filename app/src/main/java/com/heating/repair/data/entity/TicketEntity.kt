package com.heating.repair.data.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.heating.repair.model.TicketStatus
import com.heating.repair.model.VisitResult
import java.util.UUID

/**
 * 工单实体。
 *
 * 同步预留字段（第一版恒为 LOCAL，接入 NAS 后启用）：
 * - rev        版本号，每次修改 +1，用于冲突判定
 * - deviceId   最后修改设备
 * - syncState  LOCAL / PENDING / SYNCED
 * - deletedAt  软删除标记，同步时作为「删除事件」传播
 */
@Entity(
    tableName = "tickets",
    indices = [
        Index("updatedAt"),
        Index("status"),
        Index("deletedAt"),
        Index("visitAt"),
        Index(value = ["community", "status"])
    ]
)
data class TicketEntity(
    @PrimaryKey val id: String = UUID.randomUUID().toString(),
    val community: String = "",
    val building: String = "",
    val unit: String = "",
    val room: String = "",
    val owner: String = "",
    val phone: String = "",
    val phone2: String = "",
    val content: String = "",
    val status: TicketStatus = TicketStatus.UNDONE,
    val contactNote: String = "",
    val assignee: String = "",
    val source: String = "PASTE",
    val rawText: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val completedAt: Long? = null,
    /** 上门时间：绝对时间戳（方案乙），null = 未填写 */
    val visitAt: Long? = null,
    /** 完成时的处理结果；null = 未选择 */
    val resultType: VisitResult? = null,
    /** 自定义处理结果文本 / 结果补充说明 */
    val resultNote: String = "",
    val deletedAt: Long? = null,
    val rev: Int = 1,
    val deviceId: String = "",
    val syncState: String = "LOCAL",
    /** 上次成功同步时的字段快照（JSON），用于三方合并 */
    val syncedSnapshot: String = ""
) {
    /** 地址单行展示，如「桃李春风 3号楼 2单元 501」 */
    val addressText: String
        get() = listOf(community, building, unit, room)
            .filter { it.isNotBlank() }
            .joinToString(" ")

    fun fingerprint(): String = listOf(
        phone.trim(),
        community.trim(),
        building.trim(),
        unit.trim(),
        room.trim(),
        content.trim()
    ).joinToString("|")

    /** 处理结果展示文案：自定义时优先显示手填内容 */
    val resultText: String
        get() {
            val type = resultType ?: return ""
            return if (type == VisitResult.CUSTOM) {
                resultNote.ifBlank { type.label }
            } else {
                type.label
            }
        }
}
