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
    val failed: Int = 0,
    /** 本轮发生过冲突（已自动合并）的工单 id，用于用户提示 */
    val conflictIds: List<String> = emptyList(),
    val message: String = ""
)

/**
 * 同步引擎：先 push 本地待同步工单，再 pull 服务端增量。
 * 冲突用「上次同步快照」做字段级三方合并。
 */
class SyncEngine(
    private val repository: SyncStore,
    private val prefs: SyncStateStore,
    private val api: SyncRemote,
    private val deviceId: String,
    private val deviceName: String,
    scope: kotlinx.coroutines.CoroutineScope
) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    /** 共享同步任务闸门：独立 scope，不依附调用者；并发触发时合并为一轮 */
    private val syncGate = SyncGate<Result<SyncReport>>(scope)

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
                val conflictIds = (pushReport.conflictIds + pullReport.conflictIds).distinct()
                val conflicts = pushReport.conflicts + pullReport.conflicts
                if (conflictIds.isNotEmpty()) prefs.recordConflicts(conflictIds)
                val messageParts = mutableListOf(
                    "推送 ${pushReport.pushed} 条",
                    "拉取 ${pullReport.pulled} 条",
                    "冲突 $conflicts 条"
                )
                if (pushReport.failed > 0) messageParts += "失败 ${pushReport.failed} 条（下次重试）"
                if (pushReport.skipped > 0) messageParts += "跳过 ${pushReport.skipped} 条"
                SyncReport(
                    pushed = pushReport.pushed,
                    pulled = pullReport.pulled,
                    conflicts = conflicts,
                    skipped = pushReport.skipped,
                    failed = pushReport.failed,
                    conflictIds = conflictIds,
                    message = messageParts.joinToString("，")
                )
            }.onFailure { prefs.setError(it.message ?: "同步失败") }
        }
    }

    // ---------------- push ----------------

    private suspend fun pushPending(baseUrl: String, token: String): SyncReport {
        val pendingTickets = repository.pendingForSync()
        val pendingHistory = repository.pendingHistory().groupBy { it.ticketId }

        // 待推送 = 未同步的工单 + 虽已同步但仍有未同步历史的工单（如拨号历史）
        val toPush = LinkedHashMap<String, TicketEntity>()
        pendingTickets.forEach { toPush[it.id] = it }
        for (ticketId in pendingHistory.keys) {
            if (ticketId in toPush) continue
            val ticket = repository.findRaw(ticketId) ?: continue
            toPush[ticketId] = ticket
        }
        if (toPush.isEmpty()) return SyncReport()

        var pushed = 0
        var conflicts = 0
        var skipped = 0
        var failed = 0
        val conflictIds = mutableListOf<String>()

        for (ticket in toPush.values) {
            val historyItems = pendingHistory[ticket.id] ?: emptyList()
            val historyIds = historyItems.map { it.id }
            val op = PushOp(
                opId = UUID.randomUUID().toString(),
                entity = "ticket",
                id = ticket.id,
                baseRev = baseRevOf(ticket),
                entityData = ticket.toDto(),
                history = historyItems.map { it.toDto() }
            )
            val response = try {
                api.push(baseUrl, token, PushRequest(deviceId, listOf(op))).getOrElse { throw it }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: java.io.IOException) {
                // 网络断开：中止整轮（不要对每张工单反复超时）
                throw e
            } catch (e: Exception) {
                // 单条失败（HTTP 错误等）：只跳过这一条，下一轮会重试
                failed++
                continue
            }
            val result = response.results.firstOrNull()
            if (result == null) {
                failed++
                continue
            }
            when (result.status) {
                "applied" -> {
                    val newRev = result.newRev ?: ticket.rev
                    repository.markSynced(ticket.id, newRev, snapshotJson(ticket, newRev))
                    repository.markHistorySynced(historyIds)
                    pushed++
                }
                "duplicate" -> {
                    // 服务端已有这次操作：按当前本地版本标记已同步；
                    // 随后的 pull 如果发现服务端版本更新，会覆盖校准本地。
                    val newRev = result.newRev ?: ticket.rev
                    repository.markSynced(ticket.id, newRev, snapshotJson(ticket, newRev))
                    repository.markHistorySynced(historyIds)
                    skipped++
                }
                "conflict" -> {
                    conflicts++
                    conflictIds += ticket.id
                    val server = result.server
                    if (server == null) {
                        skipped++
                        continue
                    }
                    val merged = SyncMerge.merge(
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
                        rev = server.rev,
                        // 以服务端版本作为新的合并基线；合并结果仍待推送
                        syncState = TicketRepository.SYNC_DIRTY,
                        syncedSnapshot = snapshotJson(server)
                    )
                    repository.upsertRaw(mergedTicket)

                    // 用服务端版本作为 base 重推
                    val retryResponse = try {
                        api.push(
                            baseUrl,
                            token,
                            PushRequest(
                                deviceId,
                                listOf(
                                    op.copy(
                                        opId = UUID.randomUUID().toString(),
                                        baseRev = baseRevOf(mergedTicket),
                                        entityData = mergedTicket.toDto()
                                    )
                                )
                            )
                        ).getOrElse { throw it }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: java.io.IOException) {
                        throw e
                    } catch (e: Exception) {
                        failed++
                        continue
                    }
                    val r = retryResponse.results.firstOrNull()
                    if (r == null) {
                        failed++
                        continue
                    }
                    when (r.status) {
                        "applied" -> {
                            val newRev = r.newRev ?: (server.rev + 1)
                            repository.markSynced(mergedTicket.id, newRev, snapshotJson(mergedTicket, newRev))
                            repository.markHistorySynced(historyIds)
                            pushed++
                        }
                        "duplicate" -> {
                            val newRev = r.newRev ?: server.rev
                            repository.markSynced(mergedTicket.id, newRev, snapshotJson(mergedTicket, newRev))
                            repository.markHistorySynced(historyIds)
                            skipped++
                        }
                        "conflict" -> {
                            // 又冲突：mergedTicket 已以 server.rev 为基线保存，下一轮继续
                            conflicts++
                            if (ticket.id !in conflictIds) conflictIds += ticket.id
                        }
                        else -> failed++
                    }
                }
                else -> failed++
            }
        }
        return SyncReport(
            pushed = pushed,
            conflicts = conflicts,
            skipped = skipped,
            failed = failed,
            conflictIds = conflictIds
        )
    }

    // ---------------- pull ----------------

    private suspend fun pullChanges(baseUrl: String, token: String): SyncReport {
        var since = prefs.state.value.lastSeq
        var pulled = 0
        var conflicts = 0
        var rounds = 0
        val conflictIds = mutableListOf<String>()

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
                    conflictIds += dto.id
                    val merged = SyncMerge.merge(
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
        return SyncReport(pulled = pulled, conflicts = conflicts, conflictIds = conflictIds)
    }

    // ---------------- 快照（含 _baseRev 元数据，仍存 JSON，不改 DB 结构） ----------------

    /** 快照 JSON：当前字段 + `_baseRev`（该快照对应的服务端版本）。 */
    private fun snapshotJson(ticket: TicketEntity, baseRev: Int): String {
        val map = ticket.toFieldMap().toMutableMap()
        map[BASE_REV_KEY] = baseRev.toString()
        return json.encodeToString(kotlinx.serialization.serializer<Map<String, String>>(), map)
    }

    private fun snapshotJson(dto: TicketDto): String {
        val map = dto.toFieldMap().toMutableMap()
        map[BASE_REV_KEY] = dto.rev.toString()
        return json.encodeToString(kotlinx.serialization.serializer<Map<String, String>>(), map)
    }

    /**
     * 推送时使用的服务端基线版本：
     * - 新快照：读 `_baseRev`（连续多次本地修改期间保持不变，才是服务端真实 rev）；
     * - 旧数据/旧快照：没有 `_baseRev` 时沿用旧的 rev-1 回退（兼容，冲突可被合并）；
     * - 从未同步过（空快照）：0。
     */
    private fun baseRevOf(ticket: TicketEntity): Int {
        if (ticket.syncedSnapshot.isBlank()) return 0
        decodeSnapshot(ticket.syncedSnapshot)[BASE_REV_KEY]?.toIntOrNull()?.let { return it }
        return (ticket.rev - 1).coerceAtLeast(0)
    }

    private fun decodeSnapshot(raw: String): Map<String, String> =
        runCatching {
            json.decodeFromString(kotlinx.serialization.serializer<Map<String, String>>(), raw)
        }.getOrDefault(emptyMap())

    private companion object {
        const val BASE_REV_KEY = "_baseRev"
    }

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
