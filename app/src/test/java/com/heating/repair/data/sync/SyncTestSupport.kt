package com.heating.repair.data.sync

import com.heating.repair.data.entity.HistoryEntity
import com.heating.repair.data.entity.TicketEntity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Phase 2 同步引擎测试用的内存假实现（不依赖 Android / Room）。 */

fun pairedState(
    baseUrl: String = "https://sync.test",
    lastSeq: Long = 0,
    conflictCount: Int = 0
) = SyncPrefs.SyncState(
    enabled = true,
    baseUrl = baseUrl,
    token = "token-1",
    operatorName = "测试操作人",
    serverId = "test-server",
    lastSeq = lastSeq,
    conflictCount = conflictCount
)

class FakeSyncStateStore(initial: SyncPrefs.SyncState = pairedState()) : SyncStateStore {
    private val _state = MutableStateFlow(initial)
    override val state: StateFlow<SyncPrefs.SyncState> = _state
    val conflictRecords = mutableListOf<List<String>>()
    var savedError: String? = null
    var markSyncedCalls = 0

    override fun saveBind(baseUrl: String, token: String, operatorName: String, serverId: String) {
        _state.value = _state.value.copy(
            enabled = true, baseUrl = baseUrl, token = token, operatorName = operatorName, serverId = serverId
        )
    }

    override fun setLastSeq(seq: Long) {
        _state.value = _state.value.copy(lastSeq = seq)
    }

    override fun markSynced(at: Long) {
        markSyncedCalls++
        _state.value = _state.value.copy(lastSyncAt = at, lastError = "")
    }

    override fun setError(message: String) {
        savedError = message
        _state.value = _state.value.copy(lastError = message)
    }

    override fun recordConflicts(ids: List<String>) {
        val distinct = ids.distinct()
        conflictRecords += distinct
        _state.value = _state.value.copy(
            conflictCount = distinct.size, conflictIds = distinct, conflictAt = 1L
        )
    }

    override fun clearConflicts() {
        _state.value = _state.value.copy(conflictCount = 0, conflictIds = emptyList(), conflictAt = 0)
    }
}

class FakeSyncRemote : SyncRemote {
    val pushRequests = mutableListOf<PushRequest>()
    var pushHandler: (suspend (PushRequest) -> Result<PushResponse>) = { req ->
        val op = req.ops.firstOrNull()
        Result.success(
            PushResponse(
                results = if (op == null) emptyList() else listOf(PushResult(op.opId, "applied", newRev = (req.ops.firstOrNull()?.baseRev ?: 0) + 1)),
                nextSeq = 0
            )
        )
    }
    val changesSinces = mutableListOf<Long>()
    var changesHandler: (Long) -> Result<ChangesResponse> = { since ->
        Result.success(ChangesResponse(nextSeq = since, hasMore = false))
    }
    val ticketStateCalls = mutableListOf<String>()
    var ticketStateHandler: (String) -> Result<TicketStateDto> = { id ->
        Result.success(TicketStateDto(id = id, exists = true, deleted = false))
    }
    var waitHandler: (Long) -> Result<Long> = { since -> Result.success(since) }
    val bindCalls = mutableListOf<TicketBindCall>()

    override suspend fun bind(
        baseUrl: String, operatorName: String, deviceId: String, deviceName: String,
        requestKey: String, resubmit: Boolean
    ): Result<BindOutcome> {
        bindCalls += TicketBindCall(operatorName, requestKey, resubmit)
        return Result.failure(UnsupportedOperationException("not used"))
    }

    override suspend fun changes(baseUrl: String, token: String, since: Long, limit: Int): Result<ChangesResponse> {
        changesSinces += since
        return changesHandler(since)
    }

    override suspend fun push(baseUrl: String, token: String, request: PushRequest): Result<PushResponse> {
        pushRequests += request
        return pushHandler(request)
    }

    override suspend fun waitChange(baseUrl: String, token: String, since: Long, timeoutSec: Int): Result<Long> =
        waitHandler(since)

    override suspend fun ticketState(baseUrl: String, token: String, id: String): Result<TicketStateDto> {
        ticketStateCalls += id
        return ticketStateHandler(id)
    }
}

data class TicketBindCall(val operatorName: String, val requestKey: String, val resubmit: Boolean)

class FakeSyncStore : SyncStore {
    val tickets = linkedMapOf<String, TicketEntity>()
    val histories = mutableListOf<HistoryEntity>()

    override suspend fun findRaw(id: String): TicketEntity? = tickets[id]
    override suspend fun pendingForSync(): List<TicketEntity> = tickets.values.filter { it.syncState != "SYNCED" }
    override suspend fun pendingHistory(): List<HistoryEntity> = histories.filter { !it.synced }
    override suspend fun pendingCount(): Int = tickets.values.count { it.syncState != "SYNCED" }
    override suspend fun upsertRaw(ticket: TicketEntity) {
        tickets[ticket.id] = ticket
    }

    override suspend fun markSynced(id: String, newRev: Int, snapshotJson: String, expectedRev: Int): Boolean {
        val t = tickets[id] ?: return false
        return if (t.rev != expectedRev) {
            // 推送期间本地又改了：只更新同步基线，保留本地字段/rev/DIRTY
            tickets[id] = t.copy(syncedSnapshot = snapshotJson)
            false
        } else {
            tickets[id] = t.copy(rev = newRev, syncState = "SYNCED", syncedSnapshot = snapshotJson)
            true
        }
    }

    override suspend fun applyRemoteTicket(ticket: TicketDto): Boolean {
        val local = tickets[ticket.id]
        if (local == null || local.syncState == "SYNCED") {
            tickets[ticket.id] = ticket.toEntity("SYNCED").copy(syncedSnapshot = SyncSnapshot.of(ticket))
            return false
        }
        val merged = SyncMerge.merge(
            base = SyncSnapshot.decode(local.syncedSnapshot),
            mine = local.toFieldMap(),
            server = ticket.toFieldMap()
        )
        tickets[ticket.id] = local.withMergedFields(merged).copy(
            rev = ticket.rev,
            syncState = "DIRTY",
            syncedSnapshot = SyncSnapshot.of(ticket)
        )
        return true
    }

    override suspend fun mergeWithServerForRetry(ticketId: String, server: TicketDto): TicketEntity? {
        val local = tickets[ticketId] ?: return null
        val merged = SyncMerge.merge(
            base = SyncSnapshot.decode(local.syncedSnapshot),
            mine = local.toFieldMap(),
            server = server.toFieldMap()
        )
        val mergedTicket = local.withMergedFields(merged).copy(
            rev = server.rev,
            syncState = "DIRTY",
            syncedSnapshot = SyncSnapshot.of(server)
        )
        tickets[ticketId] = mergedTicket
        return mergedTicket
    }

    override suspend fun allHistory(): List<HistoryEntity> = histories.toList()
    override suspend fun insertRemoteHistory(items: List<HistoryEntity>) {
        histories += items.map { it.copy(synced = true) }
    }

    override suspend fun markHistorySynced(ids: List<String>) {
        val set = ids.toSet()
        for (i in histories.indices) {
            if (histories[i].id in set) histories[i] = histories[i].copy(synced = true)
        }
    }
}

fun ticket(
    id: String = "t1",
    rev: Int = 1,
    syncState: String = "DIRTY",
    snapshot: String = "",
    owner: String = "业主",
    community: String = "小区",
    deletedAt: Long? = null,
    assignee: String = "",
    content: String = "报修内容"
): TicketEntity = TicketEntity(
    id = id,
    community = community,
    owner = owner,
    content = content,
    assignee = assignee,
    deletedAt = deletedAt,
    rev = rev,
    syncState = syncState,
    syncedSnapshot = snapshot,
    createdAt = 1_700_000_000_000,
    updatedAt = 1_700_000_000_000
)

fun history(
    id: String,
    ticketId: String = "t1",
    synced: Boolean = false,
    action: String = "CONTACT",
    operatorName: String = "测试操作人"
): HistoryEntity = HistoryEntity(
    id = id,
    ticketId = ticketId,
    operator = operatorName,
    synced = synced,
    action = action,
    detail = "拨打了业主电话",
    createdAt = 1_700_000_000_000
)

fun snapshotMap(snapshot: String): Map<String, String> =
    runCatching { kotlinx.serialization.json.Json.decodeFromString<Map<String, String>>(snapshot) }
        .getOrDefault(emptyMap())

fun snapshotBaseRev(snapshot: String): Int? = snapshotMap(snapshot)["_baseRev"]?.toIntOrNull()

fun snapshotWithBaseRev(t: TicketEntity, baseRev: Int): String {
    val map = t.toFieldMap().toMutableMap()
    map["_baseRev"] = baseRev.toString()
    return kotlinx.serialization.json.Json.encodeToString(map)
}

fun appliedResponse(opId: String, newRev: Int): PushResponse =
    PushResponse(results = listOf(PushResult(opId = opId, status = "applied", newRev = newRev)), nextSeq = 1)
