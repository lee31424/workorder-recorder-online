package com.heating.repair.data.repo

import com.heating.repair.data.dao.HistoryDao
import com.heating.repair.data.dao.TicketDao
import com.heating.repair.data.entity.HistoryEntity
import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.model.HistoryAction
import com.heating.repair.model.TicketSource
import com.heating.repair.model.TicketStatus
import com.heating.repair.model.VisitResult
import com.heating.repair.util.TextClean
import com.heating.repair.util.VisitTime
import kotlinx.coroutines.flow.Flow

/**
 * 工单仓库：所有写操作在这里统一补 updatedAt / rev / deviceId 并写历史。
 * UI 层只和它打交道，不直接碰 DAO。
 */
class TicketRepository(
    private val ticketDao: TicketDao,
    private val historyDao: HistoryDao,
    private val deviceId: String,
    private val operatorProvider: () -> String = { "" },
    private val clock: () -> Long = System::currentTimeMillis
) {

    fun observeActive(): Flow<List<TicketEntity>> = ticketDao.observeActive()
    fun observeDeleted(): Flow<List<TicketEntity>> = ticketDao.observeDeleted()
    fun observeTicket(id: String): Flow<TicketEntity?> = ticketDao.observeById(id)
    fun observeHistory(ticketId: String): Flow<List<HistoryEntity>> = historyDao.observeByTicket(ticketId)
    fun observeActiveCount(): Flow<Int> = ticketDao.observeActiveCount()
    fun observeCountByStatus(status: TicketStatus): Flow<Int> =
        ticketDao.observeCountByStatus(status.label)

    suspend fun getTicket(id: String): TicketEntity? = ticketDao.findById(id)

    /** 已有工单的指纹集合，用于导入时提示「疑似重复」 */
    suspend fun existingFingerprints(): Set<String> =
        ticketDao.findAllActive().map { it.fingerprint() }.toSet()

    /** 批量新建（导入确认后调用） */
    suspend fun createTickets(tickets: List<TicketEntity>, source: TicketSource): Int {
        if (tickets.isEmpty()) return 0
        val now = clock()
        val prepared = tickets.map {
            it.copy(
                contactNote = TextClean.note(it.contactNote),
                resultNote = TextClean.note(it.resultNote),
                content = TextClean.trimOnly(it.content),
                source = source.name,
                createdAt = if (it.createdAt == 0L) now else it.createdAt,
                updatedAt = now,
                rev = 1,
                deviceId = deviceId,
                syncState = SYNC_DIRTY
            )
        }
        ticketDao.upsertAll(prepared)
        val histories = prepared.map {
            HistoryEntity(
                ticketId = it.id,
                action = HistoryAction.CREATE.name,
                detail = "从「${source.label}」导入",
                deviceId = deviceId,
                createdAt = now
            )
        }
        insertHistoryAll(histories)
        return prepared.size
    }

    /** 详情页保存：按字段 diff 写历史 */
    suspend fun saveEdits(original: TicketEntity, edited: TicketEntity) {
        val cleaned = edited.copy(
            contactNote = TextClean.note(edited.contactNote),
            resultNote = TextClean.note(edited.resultNote),
            content = TextClean.trimOnly(edited.content)
        )
        val changes = diff(original, cleaned)
        if (changes.isEmpty()) return
        val now = clock()
        val saved = cleaned.copy(
            updatedAt = now,
            rev = original.rev + 1,
            deviceId = deviceId,
            syncState = SYNC_DIRTY
        )
        ticketDao.upsert(saved)
        val histories = changes.map { change ->
            val action = when (change.field) {
                FIELD_STATUS -> HistoryAction.STATUS
                FIELD_CONTACT_NOTE -> HistoryAction.NOTE
                else -> HistoryAction.EDIT
            }
            HistoryEntity(
                ticketId = saved.id,
                action = action.name,
                detail = when (change.field) {
                    FIELD_STATUS -> "状态：${change.before} → ${change.after}"
                    FIELD_CONTACT_NOTE -> "联系备注：${change.after.ifBlank { "（清空）" }}"
                    else -> "修改${change.field}：${change.before.ifBlank { "（空）" }} → ${change.after.ifBlank { "（空）" }}"
                },
                fieldName = change.field,
                before = change.before,
                after = change.after,
                deviceId = deviceId,
                createdAt = now
            )
        }
        insertHistoryAll(histories)
    }

    suspend fun setStatus(id: String, status: TicketStatus) {
        val ticket = ticketDao.findById(id) ?: return
        if (ticket.status == status) return
        val now = clock()
        val completedAt = when {
            status.isDone -> now
            else -> null
        }
        ticketDao.upsert(
            ticket.copy(
                status = status,
                completedAt = completedAt,
                updatedAt = now,
                rev = ticket.rev + 1,
                deviceId = deviceId,
                syncState = SYNC_DIRTY
            )
        )
        insertHistory(
            HistoryEntity(
                ticketId = id,
                action = HistoryAction.STATUS.name,
                detail = "状态：${ticket.status.label} → ${status.label}",
                fieldName = FIELD_STATUS,
                before = ticket.status.label,
                after = status.label,
                deviceId = deviceId,
                createdAt = now
            )
        )
    }

    suspend fun setContactNote(id: String, note: String) {
        val ticket = ticketDao.findById(id) ?: return
        val cleanNote = TextClean.note(note)
        if (ticket.contactNote == cleanNote) return
        val now = clock()
        ticketDao.upsert(
            ticket.copy(
                contactNote = cleanNote,
                updatedAt = now,
                rev = ticket.rev + 1,
                deviceId = deviceId,
                syncState = SYNC_DIRTY
            )
        )
        insertHistory(
            HistoryEntity(
                ticketId = id,
                action = HistoryAction.NOTE.name,
                detail = "联系备注：${cleanNote.ifBlank { "（清空）" }}",
                fieldName = FIELD_CONTACT_NOTE,
                before = ticket.contactNote,
                after = cleanNote,
                deviceId = deviceId,
                createdAt = now
            )
        )
    }

    /** 重复工单查询：返回匹配到的已有工单（按创建时间倒序） */
    suspend fun findDuplicates(candidate: TicketEntity): List<TicketEntity> =
        ticketDao.findDuplicates(
            phone = candidate.phone,
            community = candidate.community,
            building = candidate.building,
            unit = candidate.unit,
            room = candidate.room,
            content = candidate.content
        )

    /** 设置上门时间（null 表示清空） */
    suspend fun setVisitAt(id: String, visitAt: Long?) {
        val ticket = ticketDao.findById(id) ?: return
        if (ticket.visitAt == visitAt) return
        val now = clock()
        ticketDao.upsert(
            ticket.copy(
                visitAt = visitAt,
                updatedAt = now,
                rev = ticket.rev + 1,
                deviceId = deviceId,
                syncState = SYNC_DIRTY
            )
        )
        insertHistory(
            HistoryEntity(
                ticketId = id,
                action = HistoryAction.EDIT.name,
                detail = "上门时间：${VisitTime.label(visitAt).ifBlank { "（清空）" }}",
                fieldName = FIELD_VISIT_AT,
                before = VisitTime.label(ticket.visitAt),
                after = VisitTime.label(visitAt),
                deviceId = deviceId,
                createdAt = now
            )
        )
    }

    /**
     * 标记完成并记录处理结果。
     * result 为空时不做任何事（界面强制要求选择）。
     */
    suspend fun completeWithResult(id: String, result: VisitResult, note: String = "") {
        val ticket = ticketDao.findById(id) ?: return
        val now = clock()
        val cleanNote = TextClean.note(note)
        val wasDone = ticket.status.isDone
        ticketDao.upsert(
            ticket.copy(
                status = TicketStatus.DONE,
                completedAt = ticket.completedAt ?: now,
                resultType = result,
                resultNote = cleanNote,
                updatedAt = now,
                rev = ticket.rev + 1,
                deviceId = deviceId,
                syncState = SYNC_DIRTY
            )
        )
        val resultText = if (result == VisitResult.CUSTOM) {
            cleanNote.ifBlank { result.label }
        } else {
            result.label
        }
        if (!wasDone) {
            insertHistory(
                HistoryEntity(
                    ticketId = id,
                    action = HistoryAction.STATUS.name,
                    detail = "状态：${ticket.status.label} → ${TicketStatus.DONE.label}；处理结果：$resultText",
                    fieldName = FIELD_STATUS,
                    before = ticket.status.label,
                    after = TicketStatus.DONE.label,
                    deviceId = deviceId,
                    createdAt = now
                )
            )
        } else {
            insertHistory(
                HistoryEntity(
                    ticketId = id,
                    action = HistoryAction.EDIT.name,
                    detail = "处理结果：${ticket.resultText.ifBlank { "（空）" }} → $resultText",
                    fieldName = FIELD_RESULT,
                    before = ticket.resultText,
                    after = resultText,
                    deviceId = deviceId,
                    createdAt = now
                )
            )
        }
    }

    /** 拨号动作留痕（不计入工单 rev） */
    suspend fun logCall(id: String) {
        insertHistory(
            HistoryEntity(
                ticketId = id,
                action = HistoryAction.CONTACT.name,
                detail = "拨打了业主电话",
                deviceId = deviceId,
                createdAt = clock()
            )
        )
    }

    suspend fun softDelete(id: String) {
        val ticket = ticketDao.findById(id) ?: return
        val now = clock()
        ticketDao.softDelete(id, now)
        insertHistory(
            HistoryEntity(
                ticketId = id,
                action = HistoryAction.DELETE.name,
                detail = "删除工单（可在最近删除中恢复）",
                deviceId = deviceId,
                createdAt = now
            )
        )
        @Suppress("UNUSED_VARIABLE")
        val untouched = ticket.id
    }

    suspend fun restore(id: String) {
        val ticket = ticketDao.findById(id) ?: return
        val now = clock()
        ticketDao.restore(id, now)
        insertHistory(
            HistoryEntity(
                ticketId = id,
                action = HistoryAction.RESTORE.name,
                detail = "恢复工单",
                deviceId = deviceId,
                createdAt = now
            )
        )
        @Suppress("UNUSED_VARIABLE")
        val untouched = ticket.id
    }

    /** 永久删除（最近删除页使用） */
    suspend fun hardDelete(id: String) {
        val ticket = ticketDao.findById(id) ?: return
        ticketDao.deleteById(id)
        insertHistory(
            HistoryEntity(
                ticketId = id,
                action = HistoryAction.DELETE.name,
                detail = "永久删除工单（不可恢复）",
                deviceId = deviceId,
                createdAt = clock()
            )
        )
        @Suppress("UNUSED_VARIABLE")
        val untouched = ticket.id
    }

    suspend fun allTickets(): List<TicketEntity> = ticketDao.findAll()
    suspend fun allHistory(): List<HistoryEntity> = historyDao.findAll()

    /**
     * 回收站自动清理：删除时间早于保留期的工单会被永久删除。
     * 历史记录保留（审计用），不随工单一起删。
     */
    suspend fun purgeExpiredTrash(
        now: Long = clock(),
        retentionDays: Int = TRASH_RETENTION_DAYS
    ): Int {
        val cutoff = now - retentionDays * DAY_MILLIS
        return ticketDao.deleteDeletedBefore(cutoff)
    }

    private data class Change(val field: String, val before: String, val after: String)

    private fun diff(a: TicketEntity, b: TicketEntity): List<Change> {
        val result = mutableListOf<Change>()
        fun compare(field: String, fieldKey: String, old: String, new: String) {
            if (old != new) result += Change(fieldKey, old, new)
        }
        compare("小区", FIELD_COMMUNITY, a.community, b.community)
        compare("楼栋", FIELD_BUILDING, a.building, b.building)
        compare("单元", FIELD_UNIT, a.unit, b.unit)
        compare("房号", FIELD_ROOM, a.room, b.room)
        compare("业主", FIELD_OWNER, a.owner, b.owner)
        compare("电话", FIELD_PHONE, a.phone, b.phone)
        compare("备用电话", FIELD_PHONE2, a.phone2, b.phone2)
        compare("故障描述", FIELD_CONTENT, a.content, b.content)
        compare("维修人", FIELD_ASSIGNEE, a.assignee, b.assignee)
        compare("联系备注", FIELD_CONTACT_NOTE, a.contactNote, b.contactNote)
        compare("状态", FIELD_STATUS, a.status.label, b.status.label)
        compare("上门时间", FIELD_VISIT_AT, VisitTime.label(a.visitAt), VisitTime.label(b.visitAt))
        compare("处理结果", FIELD_RESULT, a.resultText, b.resultText)
        return result
    }

    // ---------------- 同步支持 ----------------

    suspend fun findRaw(id: String): TicketEntity? = ticketDao.findById(id)

    /** 所有还没同步到服务端的工单（含已软删除的，删除也要传播） */
    suspend fun pendingForSync(): List<TicketEntity> =
        ticketDao.findAll().filter { it.syncState != SYNC_SYNCED }

    suspend fun pendingCount(): Int =
        ticketDao.findAll().count { it.syncState != SYNC_SYNCED }

    suspend fun upsertRaw(ticket: TicketEntity) = ticketDao.upsert(ticket)

    /** 推送成功后落库：更新版本号与快照，标记已同步 */
    suspend fun markSynced(id: String, newRev: Int, snapshotJson: String) {
        val ticket = ticketDao.findById(id) ?: return
        ticketDao.upsert(
            ticket.copy(
                rev = newRev,
                syncState = SYNC_SYNCED,
                syncedSnapshot = snapshotJson
            )
        )
    }

    suspend fun insertRemoteHistory(items: List<HistoryEntity>) {
        if (items.isNotEmpty()) historyDao.insertAll(items.map { it.copy(synced = true) })
    }
    suspend fun pendingHistory(): List<HistoryEntity> = historyDao.pendingSync()

    suspend fun markHistorySynced(ids: List<String>) {
        if (ids.isNotEmpty()) historyDao.markSynced(ids)
    }
    private val _mutations = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    /** 本地发生了写入（建单/改单/删单），用于触发即时同步 */
    val mutations: kotlinx.coroutines.flow.SharedFlow<Unit> = _mutations

    private fun notifyMutation() {
        _mutations.tryEmit(Unit)
    }

    /** 所有历史记录统一补「操作人」 */
    private suspend fun insertHistory(item: HistoryEntity) {
        historyDao.insert(item.copy(operator = operatorProvider()))
        notifyMutation()
    }

    private suspend fun insertHistoryAll(items: List<HistoryEntity>) {
        val op = operatorProvider()
        historyDao.insertAll(items.map { it.copy(operator = op) })
        notifyMutation()
    }

    companion object {
        const val SYNC_LOCAL = "LOCAL"
        const val SYNC_DIRTY = "DIRTY"
        const val SYNC_SYNCED = "SYNCED"
        /** 回收站保留天数：2 周后自动永久删除 */
        const val TRASH_RETENTION_DAYS = 14
        private const val DAY_MILLIS = 24L * 60 * 60 * 1000

        const val FIELD_COMMUNITY = "小区"
        const val FIELD_BUILDING = "楼栋"
        const val FIELD_UNIT = "单元"
        const val FIELD_ROOM = "房号"
        const val FIELD_OWNER = "业主"
        const val FIELD_PHONE = "电话"
        const val FIELD_PHONE2 = "备用电话"
        const val FIELD_CONTENT = "故障描述"
        const val FIELD_ASSIGNEE = "维修人"
        const val FIELD_STATUS = "状态"
        const val FIELD_CONTACT_NOTE = "联系备注"
        const val FIELD_VISIT_AT = "上门时间"
        const val FIELD_RESULT = "处理结果"
    }
}
