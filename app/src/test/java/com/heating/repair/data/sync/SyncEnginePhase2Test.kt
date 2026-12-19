package com.heating.repair.data.sync

import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.data.sync.BindOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** 第二阶段：同步正确性（墓碑 / 推送隔离 / baseRev / duplicate / 历史） */
class SyncEnginePhase2Test {

    private fun newEngine(store: FakeSyncStore, prefs: FakeSyncStateStore, remote: FakeSyncRemote): SyncEngine =
        SyncEngine(
            repository = store,
            prefs = prefs,
            api = remote,
            deviceId = "dev-1",
            deviceName = "测试机",
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        )

    private fun noBaseSnapshot(t: TicketEntity): String = Json.encodeToString<Map<String, String>>(t.toFieldMap())

    // ---------------- 远端删除 / 墓碑优先 ----------------

    @Test
    fun `pull 远端删除优先于本地编辑 保留服务端删除时间且不写本地删除历史`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        val base = ticket(rev = 1, syncState = "SYNCED", owner = "业主", content = "报修内容")
        store.tickets["t1"] = base.copy(
            owner = "本地改的", rev = 2, syncState = "DIRTY",
            syncedSnapshot = snapshotWithBaseRev(base, 1)
        )
        val serverDto = ticket(
            id = "t1", rev = 2, owner = "业主", content = "报修内容", deletedAt = 1_700_000_123_456L
        ).toDto()
        // 第一轮先让推送暂时失败，保持本地 DIRTY，走 pull 的三方合并路径
        remote.pushHandler = { req ->
            val op = req.ops.single()
            Result.success(PushResponse(listOf(PushResult(op.opId, "error", message = "temp")), nextSeq = 0))
        }
        remote.changesHandler = { _ ->
            Result.success(
                ChangesResponse(
                    nextSeq = 7,
                    tickets = listOf(serverDto),
                    history = listOf(
                        HistoryDto(
                            id = "h-remote-del", ticketId = "t1", operator = "远端操作人",
                            action = "DELETE", detail = "删除工单", deviceId = "dev-remote",
                            createdAt = 1_700_000_123_456L
                        )
                    )
                )
            )
        }
        val report = newEngine(store, prefs, remote).syncNow().getOrThrow()
        val t = store.tickets["t1"]!!
        assertEquals(1_700_000_123_456L, t.deletedAt)
        assertEquals("本地改的", t.owner) // 本地字段改动不丢
        assertEquals("DIRTY", t.syncState)
        assertEquals(2, t.rev)
        assertEquals(2, snapshotBaseRev(t.syncedSnapshot))
        assertEquals(1, report.conflicts)
        assertTrue(report.conflictIds.contains("t1"))
        // 服务端删除历史原样落库（来源=远端操作人），本地不生成当前操作人的删除历史
        assertTrue(store.histories.any { it.id == "h-remote-del" && it.synced && it.operator == "远端操作人" && it.action == "DELETE" })
        assertFalse(store.histories.any { it.action == "DELETE" && it.operator == "测试操作人" })
        // 冲突提示记录
        assertEquals(listOf(listOf("t1")), prefs.conflictRecords)
        assertEquals(1, prefs.state.value.conflictCount)
    }

    @Test
    fun `pull 已同步工单收到远端删除直接应用墓碑并记录基线版本`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        val base = ticket(rev = 2, syncState = "SYNCED", owner = "业主", content = "报修内容")
        store.tickets["t2"] = base.copy(syncedSnapshot = snapshotWithBaseRev(base, 2))
        val dto = ticket(id = "t2", rev = 3, owner = "业主", content = "报修内容", deletedAt = 1_700_000_222_333L).toDto()
        remote.changesHandler = { Result.success(ChangesResponse(nextSeq = 9, tickets = listOf(dto))) }
        newEngine(store, prefs, remote).syncNow().getOrThrow()
        val t = store.tickets["t2"]!!
        assertEquals(1_700_000_222_333L, t.deletedAt)
        assertEquals("SYNCED", t.syncState)
        assertEquals(3, t.rev)
        assertEquals(3, snapshotBaseRev(t.syncedSnapshot))
        assertTrue(store.histories.isEmpty()) // 没有伪造本地删除历史
    }

    // ---------------- 单条推送失败隔离 ----------------

    @Test
    fun `单条推送失败不阻塞其余工单 下轮仍会重试失败项`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        listOf("t1", "t2", "t3").forEach { store.tickets[it] = ticket(id = it, rev = 1) }
        remote.pushHandler = { req ->
            val op = req.ops.single()
            if (op.id == "t2") Result.failure(IllegalStateException("HTTP 500: boom"))
            else Result.success(appliedResponse(op.opId, 2))
        }
        val report = newEngine(store, prefs, remote).syncNow().getOrThrow()
        assertEquals(listOf("t1", "t2", "t3"), remote.pushRequests.map { it.ops.single().id })
        assertEquals("SYNCED", store.tickets["t1"]!!.syncState)
        assertEquals(2, store.tickets["t1"]!!.rev)
        assertEquals("DIRTY", store.tickets["t2"]!!.syncState)
        assertEquals(1, store.tickets["t2"]!!.rev)
        assertEquals("SYNCED", store.tickets["t3"]!!.syncState)
        assertEquals(1, report.failed)
        assertEquals(2, report.pushed)

        // 下一轮只重推 t2
        remote.pushRequests.clear()
        remote.pushHandler = { req ->
            val op = req.ops.single()
            Result.success(appliedResponse(op.opId, 2))
        }
        val report2 = newEngine(store, prefs, remote).syncNow().getOrThrow()
        assertEquals(listOf("t2"), remote.pushRequests.map { it.ops.single().id })
        assertEquals("SYNCED", store.tickets["t2"]!!.syncState)
        assertEquals(1, report2.pushed)
    }

    @Test
    fun `网络异常仍中止整轮同步并保留待同步状态`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        listOf("t1", "t2").forEach { store.tickets[it] = ticket(id = it, rev = 1) }
        var attempts = 0
        remote.pushHandler = { attempts++; Result.failure(IOException("offline")) }
        val result = newEngine(store, prefs, remote).syncNow()
        assertTrue(result.isFailure)
        assertEquals(1, attempts)
        assertEquals("DIRTY", store.tickets["t1"]!!.syncState)
        assertEquals("DIRTY", store.tickets["t2"]!!.syncState)
        assertNotNull(prefs.savedError)
    }

    // ---------------- baseRev ----------------

    @Test
    fun `baseRev 来自快照元数据 连续本地修改不误用 rev-1`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        val serverV2 = ticket(rev = 2, syncState = "SYNCED", owner = "业主", content = "报修内容")
        store.tickets["t1"] = serverV2.copy(
            rev = 4, owner = "本地改1", syncState = "DIRTY",
            syncedSnapshot = snapshotWithBaseRev(serverV2, 2)
        )
        val observed = mutableListOf<Int>()
        remote.pushHandler = { req ->
            val op = req.ops.single()
            observed += op.baseRev
            Result.success(appliedResponse(op.opId, op.baseRev + 1))
        }
        val engine = newEngine(store, prefs, remote)
        engine.syncNow().getOrThrow()
        assertEquals(listOf(2), observed)
        var t = store.tickets["t1"]!!
        assertEquals(3, t.rev)
        assertEquals("SYNCED", t.syncState)
        assertEquals(3, snapshotBaseRev(t.syncedSnapshot))

        // 再次本地修改（rev 只增不改快照），下一轮 baseRev 必须是上次服务端 rev=3
        store.tickets["t1"] = t.copy(rev = 4, owner = "第二次本地修改", syncState = "DIRTY")
        engine.syncNow().getOrThrow()
        assertEquals(listOf(2, 3), observed)
        t = store.tickets["t1"]!!
        assertEquals(4, t.rev)
        assertEquals("SYNCED", t.syncState)
        assertEquals(4, snapshotBaseRev(t.syncedSnapshot))
    }

    @Test
    fun `旧快照没有 baseRev 元数据时回退 rev-1 且首推为 0`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        store.tickets["legacy"] = ticket(id = "legacy", rev = 3, syncState = "DIRTY", snapshot = noBaseSnapshot(ticket(rev = 1)))
        store.tickets["fresh"] = ticket(id = "fresh", rev = 1, syncState = "DIRTY", snapshot = "")
        val observed = mutableListOf<Pair<String, Int>>()
        remote.pushHandler = { req ->
            val op = req.ops.single()
            observed += op.id to op.baseRev
            Result.success(appliedResponse(op.opId, op.baseRev + 1))
        }
        newEngine(store, prefs, remote).syncNow().getOrThrow()
        assertEquals(listOf("legacy" to 2, "fresh" to 0), observed)
    }

    @Test
    fun `pull 合并后以服务端 rev 作为新的 baseRev`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        val base = ticket(rev = 1, syncState = "SYNCED", owner = "业主", content = "报修内容")
        store.tickets["t1"] = base.copy(
            owner = "本地改的", rev = 2, syncState = "DIRTY",
            syncedSnapshot = snapshotWithBaseRev(base, 1)
        )
        val dto = ticket(rev = 3, owner = "业主", content = "服务端改了内容").toDto()
        remote.changesHandler = { Result.success(ChangesResponse(nextSeq = 4, tickets = listOf(dto))) }
        val observed = mutableListOf<Int>()
        var firstPushFails = true
        remote.pushHandler = { req ->
            val op = req.ops.single()
            observed += op.baseRev
            if (firstPushFails) {
                Result.success(PushResponse(listOf(PushResult(op.opId, "error", message = "temp")), nextSeq = 0))
            } else {
                Result.success(appliedResponse(op.opId, op.baseRev + 1))
            }
        }
        val engine = newEngine(store, prefs, remote)
        engine.syncNow().getOrThrow()
        firstPushFails = false
        remote.changesHandler = { since -> Result.success(ChangesResponse(nextSeq = since)) }
        var t = store.tickets["t1"]!!
        assertEquals("DIRTY", t.syncState)
        assertEquals(3, snapshotBaseRev(t.syncedSnapshot))
        assertEquals("服务端改了内容", t.content)
        assertEquals("本地改的", t.owner)

        engine.syncNow().getOrThrow()
        assertEquals(listOf(1, 3), observed)
        t = store.tickets["t1"]!!
        assertEquals("SYNCED", t.syncState)
        assertEquals(4, t.rev)
        assertEquals(4, snapshotBaseRev(t.syncedSnapshot))
    }

    // ---------------- duplicate ----------------

    @Test
    fun `duplicate 分支把工单和随行历史都标记已同步`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        store.tickets["t1"] = ticket(rev = 5, syncState = "DIRTY", snapshot = snapshotWithBaseRev(ticket(rev = 2), 2))
        store.histories += history("h1", ticketId = "t1", synced = false)
        remote.pushHandler = { req ->
            val op = req.ops.single()
            Result.success(
                PushResponse(
                    results = listOf(PushResult(opId = op.opId, status = "duplicate", newRev = null)),
                    nextSeq = 3
                )
            )
        }
        val report = newEngine(store, prefs, remote).syncNow().getOrThrow()
        val t = store.tickets["t1"]!!
        assertEquals("SYNCED", t.syncState)
        assertEquals(5, t.rev)
        assertEquals(5, snapshotBaseRev(t.syncedSnapshot))
        assertTrue(store.histories.single { it.id == "h1" }.synced)
        assertEquals(1, report.skipped)
        assertEquals(0, report.failed)
    }

    // ---------------- 历史记录 / 拨号历史 / 冲突重试历史 ----------------

    @Test
    fun `已同步工单的拨号历史会随工单补推并标记已同步`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        val synced = ticket(rev = 3, syncState = "SYNCED", owner = "业主")
        store.tickets["t1"] = synced.copy(syncedSnapshot = snapshotWithBaseRev(synced, 3))
        store.histories += history("h-call", ticketId = "t1", synced = false, action = "CONTACT")
        val ops = mutableListOf<PushOp>()
        remote.pushHandler = { req ->
            val op = req.ops.single()
            ops += op
            Result.success(appliedResponse(op.opId, op.baseRev + 1))
        }
        val report = newEngine(store, prefs, remote).syncNow().getOrThrow()
        assertEquals(1, remote.pushRequests.size)
        val op = ops.single()
        assertEquals("t1", op.id)
        assertEquals(3, op.baseRev)
        assertNotNull(op.entityData)
        assertEquals(listOf("h-call"), op.history.map { it.id })
        assertTrue(store.histories.single { it.id == "h-call" }.synced)
        val t = store.tickets["t1"]!!
        assertEquals("SYNCED", t.syncState)
        assertEquals(4, t.rev)
        assertEquals(4, snapshotBaseRev(t.syncedSnapshot))
        assertEquals(1, report.pushed)
        assertTrue(store.pendingHistory().isEmpty())
    }

    @Test
    fun `冲突重试成功后同步随行历史并记录冲突提示`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        val base = ticket(rev = 1, syncState = "SYNCED", owner = "业主", content = "报修内容")
        store.tickets["t1"] = base.copy(
            owner = "本地改的", rev = 2, syncState = "DIRTY",
            syncedSnapshot = snapshotWithBaseRev(base, 1)
        )
        store.histories += history("h1", ticketId = "t1", synced = false, action = "EDIT")
        var call = 0
        val ops = mutableListOf<PushOp>()
        remote.pushHandler = { req ->
            val op = req.ops.single()
            ops += op
            call++
            if (call == 1) {
                val serverDto = ticket(id = "t1", rev = 2, syncState = "SYNCED", owner = "服务端改的", content = "报修内容").toDto()
                Result.success(
                    PushResponse(
                        results = listOf(
                            PushResult(opId = op.opId, status = "conflict", server = serverDto, fieldConflicts = listOf("owner"))
                        ),
                        nextSeq = 2
                    )
                )
            } else {
                Result.success(appliedResponse(op.opId, 3))
            }
        }
        val report = newEngine(store, prefs, remote).syncNow().getOrThrow()
        assertEquals(2, remote.pushRequests.size)
        assertEquals(1, ops[0].baseRev)
        assertEquals(2, ops[1].baseRev)
        assertEquals("本地改的", ops[1].entityData?.owner) // 双方都改 → 本地优先
        val t = store.tickets["t1"]!!
        assertEquals("SYNCED", t.syncState)
        assertEquals(3, t.rev)
        assertEquals(3, snapshotBaseRev(t.syncedSnapshot))
        assertTrue(store.histories.single { it.id == "h1" }.synced)
        assertEquals(1, report.conflicts)
        assertTrue(report.conflictIds.contains("t1"))
        assertEquals(listOf(listOf("t1")), prefs.conflictRecords)
    }

    @Test
    fun `冲突重试中服务端墓碑优先并保留删除时间`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        val base = ticket(rev = 1, syncState = "SYNCED", owner = "业主", content = "报修内容")
        store.tickets["t1"] = base.copy(
            owner = "本地改的", rev = 2, syncState = "DIRTY",
            syncedSnapshot = snapshotWithBaseRev(base, 1)
        )
        var call = 0
        val ops = mutableListOf<PushOp>()
        remote.pushHandler = { req ->
            val op = req.ops.single()
            ops += op
            call++
            if (call == 1) {
                val serverDto = ticket(
                    id = "t1", rev = 2, syncState = "SYNCED", owner = "业主",
                    content = "报修内容", deletedAt = 1_700_000_777_000L
                ).toDto()
                Result.success(
                    PushResponse(
                        results = listOf(PushResult(opId = op.opId, status = "conflict", server = serverDto)),
                        nextSeq = 2
                    )
                )
            } else {
                Result.success(appliedResponse(op.opId, 3))
            }
        }
        newEngine(store, prefs, remote).syncNow().getOrThrow()
        assertEquals(1_700_000_777_000L, ops[1].entityData?.deletedAt)
        val t = store.tickets["t1"]!!
        assertEquals(1_700_000_777_000L, t.deletedAt)
        assertEquals("SYNCED", t.syncState)
        assertEquals(3, snapshotBaseRev(t.syncedSnapshot))
        assertTrue(prefs.conflictRecords.flatten().contains("t1"))
    }

    @Test
    fun `没有待推送数据时不产生推送请求`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        newEngine(store, prefs, remote).syncNow().getOrThrow()
        assertTrue(remote.pushRequests.isEmpty())
        assertEquals(listOf(0L), remote.changesSinces)
    }
}
