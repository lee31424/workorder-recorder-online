package com.heating.repair.data.sync

import com.heating.repair.data.entity.HistoryEntity
import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.data.repo.TicketRepository
import com.heating.repair.model.TicketStatus
import kotlinx.serialization.json.Json
import java.util.UUID

data class SyncReport(
    val pushed: Int = 0,
    val pulled: Int = 0,
    val conflicts: Int = 0,
    val skipped: Int = 0,
    val message: String = ""
)

/**
 * 同步引擎：先 push 本地待同步工单，再 pull 服务端增量。
 * 冲突用「上次同步快照」做字段级三方合并。
 */
class SyncEngine(
    private val repository: TicketRepository,
    private val prefs: SyncPrefs,
    private val api: SyncApi,
    private val deviceId: String,
    private val deviceName: String,
    scope: kotlinx.coroutines.CoroutineScope
) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    /** 共享同步任务闸门：独立 scope，不依附调用者；并发触发时合并为一轮 */
    private val syncGate = SyncGate<Result<SyncReport>>(scope)

    companion object {
        private val FIELDS = listOf(
            "community", "building", "unit", "room", "owner", "phone", "phone2",
            "content", "status", "contactNote", "assignee",
            "visitAt", "resultType", "resultNote",
            "deletedAt"
        )
    }

    /**
     * 提交绑定申请 / 轮询审批结果（同一接口）。
     * 通过时保存 token；等待审批返回 Pending；被拒绝返回 Rejected 消息。
     */
    suspend fun bind(
        baseUrl: String,
        operatorName: String,
        requestKey: String,
        resubmit: Boolean = false
    ): Result<BindOutcome> {
        if (operatorName.isBlank()) return Result.failure(IllegalArgumentException("请填写操作人姓名"))
        return api.bind(baseUrl, operatorName, deviceId, deviceName, requestKey, resubmit)
            .onSuccess { outcome ->
                if (outcome is BindOutcome.Approved) {
                    val response = outcome.response
                    prefs.saveBind(baseUrl, response.token, response.operatorName, response.serverId)
                }
            }
    }

    suspend fun syncNow(): Result<SyncReport> {
        val state = prefs.state.value
        if (!state.enabled) return Result.failure(IllegalStateException("同步未开启"))
        if (!state.paired) return Result.failure(IllegalStateException("还没配对"))

        // 并发调用合并为一轮共享任务；调用者取消不影响共享任务
        return syncGate.run {
            runCatching {
                val pushReport = pushPending(state.baseUrl, state.token)
                val pullReport = pullChanges(state.baseUrl, state.token)
                prefs.markSynced()
                SyncReport(
                    pushed = pushReport.pushed,
                    pulled = pullReport.pulled,
                    conflicts = pushReport.conflicts + pullReport.conflicts,
                    skipped = pushReport.skipped,
                    message = "推送 ${pushReport.pushed} 条，拉取 ${pullReport.pulled} 条，冲突 ${pushReport.conflicts + pullReport.conflicts} 条"
                )
            }.onFailure { prefs.setError(it.message ?: "同步失败") }
        }
    }

    // ---------------- push ----------------

    private suspend fun pushPending(baseUrl: String, token: String): SyncReport {
        val pending = repository.pendingForSync()
        if (pending.isEmpty()) return SyncReport()
        val pendingHistory = repository.pendingHistory().groupBy { it.ticketId }

        var pushed = 0
        var conflicts = 0
        var skipped = 0

        for (ticket in pending) {
            val baseRev = if (ticket.syncedSnapshot.isBlank()) 0 else ticket.rev - 1
            val op = PushOp(
                opId = UUID.randomUUID().toString(),
                entity = "ticket",
                id = ticket.id,
                baseRev = baseRev,
                entityData = ticket.toDto(),
                history = (pendingHistory[ticket.id] ?: emptyList()).map { it.toDto() }
            )
            val historyIds = (pendingHistory[ticket.id] ?: emptyList()).map { it.id }
            val response = api.push(baseUrl, token, PushRequest(deviceId, listOf(op)))
                .getOrElse { throw it }

            val result = response.results.firstOrNull() ?: continue
            when (result.status) {
                "applied" -> {
                    repository.markSynced(ticket.id, result.newRev ?: (ticket.rev), snapshotJson(ticket))
                    repository.markHistorySynced(historyIds)
                    pushed++
                }
                "duplicate" -> {
                    repository.markHistorySynced(historyIds)
                    skipped++
                }
                "conflict" -> {
                    conflicts++
                    val server = result.server
                    if (server == null) {
                        skipped++
                        continue
                    }
                    val merged = merge(
                        base = decodeSnapshot(ticket.syncedSnapshot),
                        mine = ticket.toFieldMap(),
                        server = server.toFieldMap()
                    )
                    val mergedTicket = ticket.copy(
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
                        resultType = com.heating.repair.model.VisitResult
                            .fromName(merged["resultType"]),
                        resultNote = merged["resultNote"].orEmpty(),
                        deletedAt = merged["deletedAt"]?.toLongOrNull(),
                        rev = server.rev
                    )
                    repository.upsertRaw(mergedTicket)

                    // 用服务端版本作为 base 重推
                    val retry = api.push(
                        baseUrl,
                        token,
                        PushRequest(
                            deviceId,
                            listOf(
                                op.copy(
                                    opId = UUID.randomUUID().toString(),
                                    baseRev = server.rev,
                                    entityData = mergedTicket.toDto()
                                )
                            )
                        )
                    ).getOrElse { throw it }
                    retry.results.firstOrNull()?.let { r ->
                        if (r.status == "applied") {
                            repository.markSynced(
                                mergedTicket.id,
                                r.newRev ?: (server.rev + 1),
                                snapshotJson(mergedTicket)
                            )
                            pushed++
                        }
                    }
                }
                else -> skipped++
            }
        }
        return SyncReport(pushed = pushed, conflicts = conflicts, skipped = skipped)
    }

    // ---------------- pull ----------------

    private suspend fun pullChanges(baseUrl: String, token: String): SyncReport {
        var since = prefs.state.value.lastSeq
        var pulled = 0
        var conflicts = 0
        var rounds = 0

        while (rounds < 10) {
            rounds++
            val response = api.changes(baseUrl, token, since)
                .getOrElse { throw it }

            for (dto in response.tickets) {
                val local = repository.findRaw(dto.id)
                if (local == null || local.syncState == TicketRepository.SYNC_SYNCED) {
                    // 覆盖本地时必须保留「本次同步快照」，否则下次冲突无法三方合并
                    repository.upsertRaw(
                        dto.toEntity(syncState = TicketRepository.SYNC_SYNCED)
                            .copy(syncedSnapshot = snapshotJson(dto))
                    )
                    pulled++
                } else {
                    // 本地有未推送修改 → 三方合并
                    conflicts++
                    val merged = merge(
                        base = decodeSnapshot(local.syncedSnapshot),
                        mine = local.toFieldMap(),
                        server = dto.toFieldMap()
                    )
                    repository.upsertRaw(
                        local.copy(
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
                            resultType = com.heating.repair.model.VisitResult
                                .fromName(merged["resultType"]),
                            resultNote = merged["resultNote"].orEmpty(),
                            deletedAt = merged["deletedAt"]?.toLongOrNull(),
                            rev = dto.rev,
                            syncState = TicketRepository.SYNC_DIRTY,
                            syncedSnapshot = snapshotJson(dto)
                        )
                    )
                }
            }

            if (response.history.isNotEmpty()) {
                val existing = repository.allHistory().map { it.id }.toSet()
                repository.insertRemoteHistory(
                    response.history.filter { it.id !in existing }.map { it.toEntity() }
                )
            }

            since = response.nextSeq
            prefs.setLastSeq(since)
            if (!response.hasMore) break
        }
        return SyncReport(pulled = pulled, conflicts = conflicts)
    }

    // ---------------- 字段级三方合并 ----------------

    private fun merge(
        base: Map<String, String>,
        mine: Map<String, String>,
        server: Map<String, String>
    ): Map<String, String> {
        val result = mutableMapOf<String, String>()
        for (field in FIELDS) {
            val b = base[field]
            val m = mine[field].orEmpty()
            val s = server[field].orEmpty()
            result[field] = when {
                m == s -> m                       // 两边一样
                m == b -> s                       // 我没改 → 用服务器
                s == b -> m                       // 服务器没改 → 用我的
                else -> m                         // 两边都改 → 本地优先（并保留冲突计数）
            }
        }
        return result
    }

    private fun snapshotJson(ticket: TicketEntity): String =
        json.encodeToString(kotlinx.serialization.serializer<Map<String, String>>(), ticket.toFieldMap())

    private fun snapshotJson(dto: TicketDto): String =
        json.encodeToString(kotlinx.serialization.serializer<Map<String, String>>(), dto.toFieldMap())

    private fun decodeSnapshot(raw: String): Map<String, String> =
        runCatching {
            json.decodeFromString(kotlinx.serialization.serializer<Map<String, String>>(), raw)
        }.getOrDefault(emptyMap())

    /**
     * 准实时等待：阻塞到服务端有新变更（或超时）。
     * 返回 true 表示有变更需要拉取。
     */
    suspend fun waitForChange(timeoutSec: Int = 25): Boolean {
        val state = prefs.state.value
        if (!state.enabled || !state.paired) return false
        val seq = api.waitChange(state.baseUrl, state.token, state.lastSeq, timeoutSec)
            .getOrElse { return false }
        return seq > state.lastSeq
    }

    /**
     * 打开工单前向服务端确认：返回 null 表示未绑定/查询失败（不阻断），
     * true 表示服务端已删除该工单。
     */
    suspend fun isDeletedOnServer(ticketId: String): Boolean? {
        val state = prefs.state.value
        if (!state.enabled || !state.paired) return null
        val dto = api.ticketState(state.baseUrl, state.token, ticketId).getOrNull() ?: return null
        return dto.deleted
    }
}

internal fun TicketEntity.toFieldMap(): Map<String, String> = mapOf(
    "community" to community,
    "building" to building,
    "unit" to unit,
    "room" to room,
    "owner" to owner,
    "phone" to phone,
    "phone2" to phone2,
    "content" to content,
    "status" to status.label,
    "contactNote" to contactNote,
    "assignee" to assignee,
    "visitAt" to (visitAt?.toString() ?: ""),
    "resultType" to (resultType?.name ?: ""),
    "resultNote" to resultNote,
    "deletedAt" to (deletedAt?.toString() ?: "")
)

internal fun TicketEntity.toDto(): TicketDto = TicketDto(
    id = id,
    community = community,
    building = building,
    unit = unit,
    room = room,
    owner = owner,
    phone = phone,
    phone2 = phone2,
    content = content,
    status = status.label,
    contactNote = contactNote,
    assignee = assignee,
    source = source,
    rawText = rawText,
    createdAt = createdAt,
    updatedAt = updatedAt,
    completedAt = completedAt,
    visitAt = visitAt,
    resultType = resultType?.name,
    resultNote = resultNote,
    deletedAt = deletedAt,
    rev = rev,
    deviceId = deviceId,
    syncState = syncState
)

internal fun TicketDto.toFieldMap(): Map<String, String> = mapOf(
    "community" to community,
    "building" to building,
    "unit" to unit,
    "room" to room,
    "owner" to owner,
    "phone" to phone,
    "phone2" to phone2,
    "content" to content,
    "status" to status,
    "contactNote" to contactNote,
    "assignee" to assignee,
    "visitAt" to (visitAt?.toString() ?: ""),
    "resultType" to (resultType ?: ""),
    "resultNote" to resultNote,
    "deletedAt" to (deletedAt?.toString() ?: "")
)

internal fun TicketDto.toEntity(syncState: String): TicketEntity = TicketEntity(
    id = id,
    community = community,
    building = building,
    unit = unit,
    room = room,
    owner = owner,
    phone = phone,
    phone2 = phone2,
    content = content,
    status = TicketStatus.fromLabel(status),
    contactNote = contactNote,
    assignee = assignee,
    source = source,
    rawText = rawText,
    createdAt = createdAt,
    updatedAt = updatedAt,
    completedAt = completedAt,
    visitAt = visitAt,
    resultType = com.heating.repair.model.VisitResult.fromName(resultType),
    resultNote = resultNote,
    deletedAt = deletedAt,
    rev = rev,
    deviceId = deviceId,
    syncState = syncState,
    syncedSnapshot = ""
)

internal fun HistoryEntity.toDto(): HistoryDto = HistoryDto(
    id = id,
    ticketId = ticketId,
    operator = operator,
    action = action,
    detail = detail,
    fieldName = fieldName,
    before = before,
    after = after,
    deviceId = deviceId,
    createdAt = createdAt
)
internal fun HistoryDto.toEntity(): HistoryEntity = HistoryEntity(
    id = id,
    ticketId = ticketId,
    operator = operator,
    action = action,
    detail = detail,
    fieldName = fieldName,
    before = before,
    after = after,
    deviceId = deviceId,
    createdAt = createdAt
)
