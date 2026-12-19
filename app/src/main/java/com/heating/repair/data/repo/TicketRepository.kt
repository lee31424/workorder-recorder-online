package com.heating.repair.data.repo

import com.heating.repair.data.dao.HistoryDao
import com.heating.repair.data.dao.TicketDao
import com.heating.repair.data.entity.HistoryEntity
import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.model.HistoryAction
import com.heating.repair.model.TicketSource
import com.heating.repair.model.TicketStatus
import com.heating.repair.model.VisitResult
import com.heating.repair.data.sync.SyncStore
import com.heating.repair.data.sync.SyncMerge
import com.heating.repair.data.sync.SyncSnapshot
import com.heating.repair.data.sync.TicketDto
import com.heating.repair.data.sync.toEntity
import com.heating.repair.data.sync.toFieldMap
import com.heating.repair.data.sync.withMergedFields
import com.heating.repair.util.TextClean
import com.heating.repair.util.VisitTime
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 工单仓库：所有写操作在这里统一补 updatedAt / rev / deviceId 并写历史。
 * UI 层只和它打交道，不直接碰 DAO。
 *
 * 数据可靠性：
 * - 每个公开写操作都在同一个 Room 事务内完成（工单写入 + 操作历史同进同退）；
 * - 写操作之间用 writeMutex 串行化，避免同进程内两次读改写交错；
 * - 同步写入（拉取/标记已同步）也走事务与写互斥，但不触发本地改动通知；
 * - 本地改动通知只在事务提交成功后发出一次。
 */
class TicketRepository(
    private val ticketDao: TicketDao,
    private val historyDao: HistoryDao,
    private val deviceId: String,
    private val operatorProvider: () -> String = { "" },
    private val clock: () -> Long = System::currentTimeMillis,
    private val transactionRunner: TransactionRunner = NoOpTransactionRunner
) : SyncStore {

    private val writeMutex = Mutex()

    private val _mutations = MutableSharedFlow<Unit>(extraBufferCapacity = 8)

    /** 本地发生了写入（建单/改单/删单），用于触发即时同步 */
    val mutations: SharedFlow<Unit> = _mutations

    private fun notifyMutation() {
        _mutations.tryEmit(Unit)
    }

    /** 在写互斥 + 事务内执行；提交成功后才按需通知本地改动 */
    private suspend fun <T> write(notify: Boolean, block: suspend () -> T): T {
        val result = writeMutex.withLock { transactionRunner.run(block) }
        if (notify) notifyMutation()
        return result
    }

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

    /** 批量新建（导入确认后调用）：工单与创建历史在同一事务内 */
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
        val histories = prepared.map {
            HistoryEntity(
                ticketId = it.id,
                action = HistoryAction.CREATE.name,
                detail = "从「${source.label}」导入",
                deviceId = deviceId,
                createdAt = now
            )
        }
        return write(notify = true) {
            ticketDao.upsertAll(prepared)
            insertHistoryRows(histories)
            prepared.size
        }
    }

    /** 详情页保存：按字段 diff 写历史；工单与历史同一事务 */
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
        write(notify = true) {
            ticketDao.upsert(saved)
            insertHistoryRows(histories)
        }
    }

    suspend fun setStatus(id: String, status: TicketStatus) {
        write(notify = true) {
            val ticket = ticketDao.findById(id) ?: return@write
            if (ticket.status == status) return@write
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
            insertHistoryRow(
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
    }

    suspend fun setContactNote(id: String, note: String) {
        write(notify = true) {
            val ticket = ticketDao.findById(id) ?: return@write
            val cleanNote = TextClean.note(note)
            if (ticket.contactNote == cleanNote) return@write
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
            insertHistoryRow(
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
        write(notify = true) {
            val ticket = ticketDao.findById(id) ?: return@write
            if (ticket.visitAt == visitAt) return@write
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
            insertHistoryRow(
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
    }

    /**
     * 标记完成并记录处理结果。
     * result 为空时不做任何事（界面强制要求选择）。
     */
    suspend fun completeWithResult(id: String, result: VisitResult, note: String = "") {
        write(notify = true) {
            val ticket = ticketDao.findById(id) ?: return@write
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
                insertHistoryRow(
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
                insertHistoryRow(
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
    }

    /** 拨号动作留痕（不计入工单 rev） */
    suspend fun logCall(id: String) {
        write(notify = true) {
            insertHistoryRow(
                HistoryEntity(
                    ticketId = id,
                    action = HistoryAction.CONTACT.name,
                    detail = "拨打了业主电话",
                    deviceId = deviceId,
                    createdAt = clock()
                )
            )
        }
    }

    suspend fun softDelete(id: String) {
        write(notify = true) {
            val now = clock()
            ticketDao.softDelete(id, now)
            insertHistoryRow(
                HistoryEntity(
                    ticketId = id,
                    action = HistoryAction.DELETE.name,
                    detail = "删除工单（可在最近删除中恢复）",
                    deviceId = deviceId,
                    createdAt = now
                )
            )
        }
    }

    suspend fun restore(id: String) {
        write(notify = true) {
            val now = clock()
            ticketDao.restore(id, now)
            insertHistoryRow(
                HistoryEntity(
                    ticketId = id,
                    action = HistoryAction.RESTORE.name,
                    detail = "恢复工单",
                    deviceId = deviceId,
                    createdAt = now
                )
            )
        }
    }

    /** 永久删除（最近删除页使用；目前仅删本机记录，不同步到其他设备） */
    suspend fun hardDelete(id: String) {
        write(notify = true) {
            ticketDao.deleteById(id)
            insertHistoryRow(
                HistoryEntity(
                    ticketId = id,
                    action = HistoryAction.DELETE.name,
                    detail = "永久删除工单（不可恢复）",
                    deviceId = deviceId,
                    createdAt = clock()
                )
            )
        }
    }

    suspend fun allTickets(): List<TicketEntity> = ticketDao.findAll()
    override suspend fun allHistory(): List<HistoryEntity> = historyDao.findAll()

    /**
     * 回收站自动清理：删除时间早于保留期的工单会被永久删除。
     * 历史记录保留（审计用），不随工单一起删。
     */
    suspend fun purgeExpiredTrash(
        now: Long = clock(),
        retentionDays: Int = TRASH_RETENTION_DAYS
    ): Int {
        val cutoff = now - retentionDays * DAY_MILLIS
        return write(notify = false) { ticketDao.deleteDeletedBefore(cutoff) }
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

    // ---------------- 同步支持（写操作同样走事务 + 写互斥，但不触发本地改动通知） ----------------

    override suspend fun findRaw(id: String): TicketEntity? = ticketDao.findById(id)

    /** 所有还没同步到服务端的工单（含已软删除的，删除也要传播） */
    override suspend fun pendingForSync(): List<TicketEntity> =
        ticketDao.findAll().filter { it.syncState != SYNC_SYNCED }

    override suspend fun pendingCount(): Int =
        ticketDao.findAll().count { it.syncState != SYNC_SYNCED }

    override suspend fun upsertRaw(ticket: TicketEntity) {
        write(notify = false) { ticketDao.upsert(ticket) }
    }

    /**
     * 推送成功后落库：
     * - 本地 rev 仍等于发起推送时的 expectedRev → 正常标记 SYNCED（rev=服务端 newRev）；
     * - 推送期间本地又被修改 → **只更新基线快照**，保留本地字段/rev/DIRTY，不把新修改标成已同步。
     */
    override suspend fun markSynced(
        id: String,
        newRev: Int,
        snapshotJson: String,
        expectedRev: Int
    ): Boolean = write(notify = false) {
        val ticket = ticketDao.findById(id) ?: return@write false
        if (ticket.rev != expectedRev) {
            ticketDao.upsert(ticket.copy(syncedSnapshot = snapshotJson))
            false
        } else {
            ticketDao.upsert(
                ticket.copy(
                    rev = newRev,
                    syncState = SYNC_SYNCED,
                    syncedSnapshot = snapshotJson
                )
            )
            true
        }
    }

    /**
     * pull 应用服务端工单：在**同一次写互斥 + 事务**内读取当前本地状态并合并/覆盖。
     * 避免「先读本地 → 合并 → 再写回」期间用户编辑被覆盖。
     * 返回 true 表示本地有未同步修改，发生了冲突合并（保持 DIRTY，下一轮推回合并结果）。
     */
    override suspend fun applyRemoteTicket(ticket: TicketDto): Boolean = write(notify = false) {
        val local = ticketDao.findById(ticket.id)
        if (local == null || local.syncState == SYNC_SYNCED) {
            ticketDao.upsert(
                ticket.toEntity(SYNC_SYNCED).copy(syncedSnapshot = SyncSnapshot.of(ticket))
            )
            false
        } else {
            val merged = SyncMerge.merge(
                base = SyncSnapshot.decode(local.syncedSnapshot),
                mine = local.toFieldMap(),
                server = ticket.toFieldMap()
            )
            ticketDao.upsert(
                local.withMergedFields(merged).copy(
                    rev = ticket.rev,
                    syncState = SYNC_DIRTY,
                    syncedSnapshot = SyncSnapshot.of(ticket)
                )
            )
            true
        }
    }

    /**
     * push 冲突后的合并：基于**当前**本地状态（用户可能在请求期间又改过）而不是发起请求时的旧对象。
     * 合并结果以服务端 rev 为新基线，仍为 DIRTY，随后立即重试推送。
     */
    override suspend fun mergeWithServerForRetry(ticketId: String, server: TicketDto): TicketEntity? =
        write(notify = false) {
            val local = ticketDao.findById(ticketId) ?: return@write null
            val merged = SyncMerge.merge(
                base = SyncSnapshot.decode(local.syncedSnapshot),
                mine = local.toFieldMap(),
                server = server.toFieldMap()
            )
            val mergedTicket = local.withMergedFields(merged).copy(
                rev = server.rev,
                syncState = SYNC_DIRTY,
                syncedSnapshot = SyncSnapshot.of(server)
            )
            ticketDao.upsert(mergedTicket)
            mergedTicket
        }

    override suspend fun insertRemoteHistory(items: List<HistoryEntity>) {
        if (items.isEmpty()) return
        write(notify = false) {
            historyDao.insertAll(items.map { it.copy(synced = true) })
        }
    }

    override suspend fun pendingHistory(): List<HistoryEntity> = historyDao.pendingSync()

    override suspend fun markHistorySynced(ids: List<String>) {
        if (ids.isEmpty()) return
        write(notify = false) { historyDao.markSynced(ids) }
    }

    /** 所有历史记录统一补「操作人」（无通知；由外层事务提交后统一通知） */
    private suspend fun insertHistoryRow(item: HistoryEntity) {
        historyDao.insert(item.copy(operator = operatorProvider()))
    }

    private suspend fun insertHistoryRows(items: List<HistoryEntity>) {
        val op = operatorProvider()
        historyDao.insertAll(items.map { it.copy(operator = op) })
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
