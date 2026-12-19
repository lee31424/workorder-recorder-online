package com.heating.repair.data.sync

import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.model.TicketStatus
import com.heating.repair.model.VisitResult
import kotlinx.serialization.json.Json

/**
 * syncedSnapshot JSON 的读写（字段快照 + `_baseRev` 元数据）。
 * 仅 JSON 内容升级，不改 Room 列结构。
 */
internal object SyncSnapshot {

    const val BASE_REV_KEY = "_baseRev"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun of(ticket: TicketEntity, baseRev: Int): String {
        val map = ticket.toFieldMap().toMutableMap()
        map[BASE_REV_KEY] = baseRev.toString()
        return json.encodeToString(kotlinx.serialization.serializer<Map<String, String>>(), map)
    }

    fun of(dto: TicketDto): String {
        val map = dto.toFieldMap().toMutableMap()
        map[BASE_REV_KEY] = dto.rev.toString()
        return json.encodeToString(kotlinx.serialization.serializer<Map<String, String>>(), map)
    }

    fun decode(raw: String): Map<String, String> =
        runCatching {
            json.decodeFromString(kotlinx.serialization.serializer<Map<String, String>>(), raw)
        }.getOrDefault(emptyMap())

    /**
     * 推送基线：
     * - 新快照读 `_baseRev`（连续本地修改期间保持不变）；
     * - 旧快照无该字段时回退旧的 rev-1；
     * - 空快照 = 0。
     */
    fun baseRevOf(ticket: TicketEntity): Int {
        if (ticket.syncedSnapshot.isBlank()) return 0
        decode(ticket.syncedSnapshot)[BASE_REV_KEY]?.toIntOrNull()?.let { return it }
        return (ticket.rev - 1).coerceAtLeast(0)
    }
}

/** 把 SyncMerge.merge 的结果写回 TicketEntity（字段映射集中一份，避免引擎与仓库两处不一致）。 */
internal fun TicketEntity.withMergedFields(merged: Map<String, String>): TicketEntity = copy(
    community = merged["community"].orEmpty(),
    building = merged["building"].orEmpty(),
    unit = merged["unit"].orEmpty(),
    room = merged["room"].orEmpty(),
    owner = merged["owner"].orEmpty(),
    phone = merged["phone"].orEmpty(),
    phone2 = merged["phone2"].orEmpty(),
    content = merged["content"].orEmpty(),
    status = TicketStatus.fromLabel(merged["status"]),
    contactNote = merged["contactNote"].orEmpty(),
    assignee = merged["assignee"].orEmpty(),
    visitAt = merged["visitAt"]?.toLongOrNull(),
    resultType = VisitResult.fromName(merged["resultType"]),
    resultNote = merged["resultNote"].orEmpty(),
    deletedAt = merged["deletedAt"]?.toLongOrNull()
)
