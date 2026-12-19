package com.heating.repair.data.sync

import com.heating.repair.data.entity.HistoryEntity
import com.heating.repair.data.entity.TicketEntity
import kotlinx.coroutines.flow.StateFlow

/**
 * SyncEngine 的三个窄接口，仅用于解耦与单元测试；生产环境由
 * SyncApi / SyncPrefs / TicketRepository 实现，行为不变（不引入新架构层）。
 */
interface SyncRemote {
    suspend fun bind(
        baseUrl: String,
        operatorName: String,
        deviceId: String,
        deviceName: String,
        requestKey: String,
        resubmit: Boolean = false
    ): Result<BindOutcome>

    suspend fun changes(baseUrl: String, token: String, since: Long, limit: Int = 500): Result<ChangesResponse>
    suspend fun push(baseUrl: String, token: String, request: PushRequest): Result<PushResponse>
    suspend fun waitChange(baseUrl: String, token: String, since: Long, timeoutSec: Int = 25): Result<Long>
    suspend fun ticketState(baseUrl: String, token: String, id: String): Result<TicketStateDto>
}

interface SyncStateStore {
    val state: StateFlow<SyncPrefs.SyncState>
    fun saveBind(baseUrl: String, token: String, operatorName: String, serverId: String)
    fun setLastSeq(seq: Long)
    fun markSynced(at: Long = System.currentTimeMillis())
    fun setError(message: String)
    fun recordConflicts(ids: List<String>)
    fun clearConflicts()
}

interface SyncStore {
    suspend fun findRaw(id: String): TicketEntity?
    suspend fun pendingForSync(): List<TicketEntity>
    suspend fun pendingHistory(): List<HistoryEntity>
    suspend fun pendingCount(): Int
    suspend fun upsertRaw(ticket: TicketEntity)
    /**
     * 推送成功：仅当本地 rev 仍等于 expectedRev（发起推送时的本地版本）才标记 SYNCED；
     * 若推送期间本地又被修改，则只把 pushed 状态记为新的同步基线（syncedSnapshot），
     * 保留本地字段/rev 与 DIRTY，返回 false。
     */
    suspend fun markSynced(id: String, newRev: Int, snapshotJson: String, expectedRev: Int): Boolean

    /** pull：读取当前本地状态并原子合并/覆盖（写互斥 + 事务内）；返回 true 表示本地有未同步修改发生冲突合并。 */
    suspend fun applyRemoteTicket(ticket: TicketDto): Boolean

    /** push 冲突：基于当前本地状态（而非发起请求时的旧对象）合并服务端版本，以服务端 rev 为新基线。 */
    suspend fun mergeWithServerForRetry(ticketId: String, server: TicketDto): TicketEntity?

    suspend fun allHistory(): List<HistoryEntity>
    suspend fun insertRemoteHistory(items: List<HistoryEntity>)
    suspend fun markHistorySynced(ids: List<String>)
}
