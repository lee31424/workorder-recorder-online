package com.heating.repair.data.sync

import com.heating.repair.data.entity.HistoryEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * 第三阶段：真实请求延迟/乱序/重复响应下的交互与竞态测试。
 * FakeSyncRemote.push 是挂起函数，可模拟"请求尚未返回"的窗口。
 */
class SyncEngineRaceTest {

    private fun newEngine(store: FakeSyncStore, prefs: FakeSyncStateStore, remote: FakeSyncRemote): SyncEngine =
        SyncEngine(
            repository = store,
            prefs = prefs,
            api = remote,
            deviceId = "dev-1",
            deviceName = "测试机",
            scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        )

    @Test
    fun `推送期间本地再次编辑 旧响应不覆盖也不标已同步 下轮补推第二次修改`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        val base = ticket(rev = 1, syncState = "SYNCED", owner = "业主", content = "报修内容")
        store.tickets["t1"] = base.copy(
            owner = "第一次本地修改", rev = 2, syncState = "DIRTY",
            syncedSnapshot = snapshotWithBaseRev(base, 1)
        )
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val observed = mutableListOf<Int>()
        var calls = 0
        remote.pushHandler = { req ->
            val op = req.ops.single()
            observed += op.baseRev
            calls++
            if (calls == 1) {
                started.complete(Unit)
                release.await()
                Result.success(appliedResponse(op.opId, 2))
            } else {
                Result.success(appliedResponse(op.opId, op.baseRev + 1))
            }
        }
        val engine = newEngine(store, prefs, remote)
        val syncing = async(Dispatchers.Default) { engine.syncNow() }
        started.await()
        // 网络请求尚未返回：用户再次修改同一工单
        val duringPush = store.tickets["t1"]!!
        store.tickets["t1"] = duringPush.copy(owner = "第二次本地修改", rev = duringPush.rev + 1, syncState = "DIRTY")
        release.complete(Unit)
        val first = syncing.await().getOrThrow()

        val afterFirst = store.tickets["t1"]!!
        assertEquals("第二次本地修改", afterFirst.owner)
        assertEquals(3, afterFirst.rev)
        assertEquals("第二次修改必须保持 DIRTY（不能因旧响应被标已同步）", "DIRTY", afterFirst.syncState)
        // 基线快照更新为第一次推送后的服务端状态（rev=2），本地字段与 rev 不被覆盖
        assertEquals(2, snapshotBaseRev(afterFirst.syncedSnapshot))
        assertEquals(0, first.pushed) // 第一次推送结果没有把新修改算作已同步
        assertEquals(listOf(1), observed)

        // 下一轮同步以 baseRev=2 补推第二次修改
        engine.syncNow().getOrThrow()
        assertEquals(listOf(1, 2), observed)
        val finalTicket = store.tickets["t1"]!!
        assertEquals("第二次本地修改", finalTicket.owner)
        assertEquals("SYNCED", finalTicket.syncState)
        assertEquals(3, finalTicket.rev)
        assertEquals(3, snapshotBaseRev(finalTicket.syncedSnapshot))
    }

    @Test
    fun `推送冲突响应返回时本地已再次修改 合并必须基于最新本地状态`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        val base = ticket(rev = 1, syncState = "SYNCED", owner = "业主", content = "报修内容")
        store.tickets["t1"] = base.copy(
            owner = "第一次本地修改", rev = 2, syncState = "DIRTY",
            syncedSnapshot = snapshotWithBaseRev(base, 1)
        )
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        val observed = mutableListOf<Int>()
        val owners = mutableListOf<String?>()
        remote.pushHandler = { req ->
            val op = req.ops.single()
            observed += op.baseRev
            owners += op.entityData?.owner
            calls++
            if (calls == 1) {
                started.complete(Unit)
                release.await()
                val server = ticket(id = "t1", rev = 2, syncState = "SYNCED", owner = "服务端修改", content = "报修内容").toDto()
                Result.success(
                    PushResponse(listOf(PushResult(opId = op.opId, status = "conflict", server = server)), nextSeq = 2)
                )
            } else {
                Result.success(appliedResponse(op.opId, 3))
            }
        }
        val engine = newEngine(store, prefs, remote)
        val syncing = async(Dispatchers.Default) { engine.syncNow() }
        started.await()
        val during = store.tickets["t1"]!!
        store.tickets["t1"] = during.copy(owner = "第二次本地修改", rev = during.rev + 1, syncState = "DIRTY")
        release.complete(Unit)
        syncing.await().getOrThrow()

        assertEquals("第二次本地修改", store.tickets["t1"]!!.owner)
        assertEquals("SYNCED", store.tickets["t1"]!!.syncState)
        assertEquals(3, store.tickets["t1"]!!.rev)
        assertEquals(3, snapshotBaseRev(store.tickets["t1"]!!.syncedSnapshot))
        // 第二次请求必须基于服务端 rev=2 且带上最新的本地修改
        assertEquals(listOf(1, 2), observed)
        assertEquals(listOf("第一次本地修改", "第二次本地修改"), owners)
    }

    @Test
    fun `网络超时重试使用同一批历史ID 不产生重复本地历史`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        val base = ticket(rev = 1, syncState = "SYNCED", owner = "业主", content = "报修内容")
        store.tickets["t1"] = base.copy(
            owner = "本地修改", rev = 2, syncState = "DIRTY",
            syncedSnapshot = snapshotWithBaseRev(base, 1)
        )
        store.histories += history("h1", ticketId = "t1", synced = false, action = "EDIT")
        val historyIdsPerAttempt = mutableListOf<List<String>>()
        var attempts = 0
        remote.pushHandler = { req ->
            val op = req.ops.single()
            historyIdsPerAttempt += op.history.map { it.id }
            attempts++
            if (attempts == 1) Result.failure(IOException("timeout"))
            else Result.success(appliedResponse(op.opId, 2))
        }
        val engine = newEngine(store, prefs, remote)
        assertTrue(engine.syncNow().isFailure)
        assertEquals("DIRTY", store.tickets["t1"]!!.syncState)
        assertFalse(store.histories.single { it.id == "h1" }.synced)

        engine.syncNow().getOrThrow()
        assertEquals(listOf(listOf("h1"), listOf("h1")), historyIdsPerAttempt)
        assertEquals(1, store.histories.count { it.id == "h1" }) // 重试没有新建/重复历史
        assertTrue(store.histories.single { it.id == "h1" }.synced)
        assertEquals("SYNCED", store.tickets["t1"]!!.syncState)
        assertEquals(2, store.tickets["t1"]!!.rev)
    }

    @Test
    fun `网络超时但服务端已应用 下一轮冲突合并后重试仍带同一历史且只存一份`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        val base = ticket(rev = 1, syncState = "SYNCED", owner = "业主", content = "报修内容")
        store.tickets["t1"] = base.copy(
            owner = "本地修改", rev = 2, syncState = "DIRTY",
            syncedSnapshot = snapshotWithBaseRev(base, 1)
        )
        store.histories += history("h1", ticketId = "t1", synced = false, action = "EDIT")
        val historyIdsPerRequest = mutableListOf<List<String>>()
        var calls = 0
        remote.pushHandler = { req ->
            val op = req.ops.single()
            historyIdsPerRequest += op.history.map { it.id }
            calls++
            when (calls) {
                1 -> Result.failure(IOException("response lost after server applied"))
                2 -> {
                    // 服务端第一轮已经应用 rev=2 且写入了 h1；新 opId/baseRev=1 → 冲突
                    val server = ticket(id = "t1", rev = 2, syncState = "SYNCED", owner = "服务端已应用", content = "报修内容").toDto()
                    Result.success(
                        PushResponse(listOf(PushResult(opId = op.opId, status = "conflict", server = server)), nextSeq = 2)
                    )
                }
                else -> Result.success(appliedResponse(op.opId, 3))
            }
        }
        val engine = newEngine(store, prefs, remote)
        assertTrue(engine.syncNow().isFailure)
        engine.syncNow().getOrThrow()
        assertTrue(historyIdsPerRequest.all { it == listOf("h1") })
        assertEquals(1, store.histories.count { it.id == "h1" })
        assertTrue(store.histories.single { it.id == "h1" }.synced)
        assertEquals("SYNCED", store.tickets["t1"]!!.syncState)
        assertEquals(3, store.tickets["t1"]!!.rev)
    }

    @Test
    fun `duplicate 带 newRev 时采用服务端返回的版本`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        store.tickets["t1"] = ticket(rev = 5, syncState = "DIRTY", snapshot = snapshotWithBaseRev(ticket(rev = 2), 2))
        store.histories += history("h1", ticketId = "t1", synced = false)
        remote.pushHandler = { req ->
            val op = req.ops.single()
            Result.success(
                PushResponse(
                    listOf(PushResult(opId = op.opId, status = "duplicate", newRev = 7)),
                    nextSeq = 3
                )
            )
        }
        newEngine(store, prefs, remote).syncNow().getOrThrow()
        val t = store.tickets["t1"]!!
        assertEquals("SYNCED", t.syncState)
        assertEquals(7, t.rev)
        assertEquals(7, snapshotBaseRev(t.syncedSnapshot))
        assertTrue(store.histories.single { it.id == "h1" }.synced)
    }

    @Test
    fun `服务端版本高于本地时冲突合并后以高版本重试`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        val base = ticket(rev = 1, syncState = "SYNCED", owner = "业主", content = "报修内容")
        store.tickets["t1"] = base.copy(
            owner = "本地改", rev = 2, syncState = "DIRTY",
            syncedSnapshot = snapshotWithBaseRev(base, 1)
        )
        var calls = 0
        val observed = mutableListOf<Int>()
        remote.pushHandler = { req ->
            val op = req.ops.single()
            observed += op.baseRev
            calls++
            if (calls == 1) {
                val server = ticket(id = "t1", rev = 5, syncState = "SYNCED", owner = "业主", content = "报修内容").toDto()
                Result.success(
                    PushResponse(listOf(PushResult(opId = op.opId, status = "conflict", server = server)), nextSeq = 5)
                )
            } else {
                Result.success(appliedResponse(op.opId, op.baseRev + 1))
            }
        }
        newEngine(store, prefs, remote).syncNow().getOrThrow()
        assertEquals(listOf(1, 5), observed)
        val t = store.tickets["t1"]!!
        assertEquals("SYNCED", t.syncState)
        assertEquals(6, t.rev)
        assertEquals(6, snapshotBaseRev(t.syncedSnapshot))
        assertEquals("本地改", t.owner)
    }

    @Test
    fun `两台设备同时修改同一工单的不同字段 合并后两边都保留`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        val base = ticket(rev = 1, syncState = "SYNCED", owner = "业主", content = "报修内容")
        store.tickets["t1"] = base.copy(
            phone = "13800000002", rev = 2, syncState = "DIRTY",
            syncedSnapshot = snapshotWithBaseRev(base, 1)
        )
        var calls = 0
        var retryOwner: String? = null
        var retryPhone: String? = null
        remote.pushHandler = { req ->
            val op = req.ops.single()
            calls++
            if (calls == 1) {
                val server = ticket(id = "t1", rev = 2, syncState = "SYNCED", owner = "另一台设备改的业主", content = "报修内容").toDto()
                Result.success(
                    PushResponse(listOf(PushResult(opId = op.opId, status = "conflict", server = server)), nextSeq = 2)
                )
            } else {
                retryOwner = op.entityData?.owner
                retryPhone = op.entityData?.phone
                Result.success(appliedResponse(op.opId, 3))
            }
        }
        newEngine(store, prefs, remote).syncNow().getOrThrow()
        assertEquals("另一台设备改的业主", retryOwner)
        assertEquals("13800000002", retryPhone)
        val t = store.tickets["t1"]!!
        assertEquals("另一台设备改的业主", t.owner)
        assertEquals("13800000002", t.phone)
        assertEquals("SYNCED", t.syncState)
    }

    @Test
    fun `多条工单带延迟连续推送 单条失败只跳过该条`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        listOf("t1", "t2", "t3").forEach { store.tickets[it] = ticket(id = it, rev = 1) }
        val order = mutableListOf<String>()
        remote.pushHandler = { req ->
            val op = req.ops.single()
            order += op.id
            delay(30)
            if (op.id == "t2") Result.failure(IllegalStateException("HTTP 500"))
            else Result.success(appliedResponse(op.opId, 2))
        }
        val report = newEngine(store, prefs, remote).syncNow().getOrThrow()
        assertEquals(listOf("t1", "t2", "t3"), order)
        assertEquals("SYNCED", store.tickets["t1"]!!.syncState)
        assertEquals("DIRTY", store.tickets["t2"]!!.syncState)
        assertEquals("SYNCED", store.tickets["t3"]!!.syncState)
        assertEquals(1, report.failed)
        assertEquals(2, report.pushed)
    }

    @Test
    fun `本地删除后服务端同时有其他字段修改 删除与远端字段都保留`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore()
        val remote = FakeSyncRemote()
        val base = ticket(rev = 1, syncState = "SYNCED", owner = "业主", content = "报修内容")
        store.tickets["t1"] = base.copy(
            deletedAt = 222_000L, rev = 2, syncState = "DIRTY",
            syncedSnapshot = snapshotWithBaseRev(base, 1)
        )
        var calls = 0
        var retryDeletedAt: Long? = null
        var retryOwner: String? = null
        remote.pushHandler = { req ->
            val op = req.ops.single()
            calls++
            if (calls == 1) {
                val server = ticket(id = "t1", rev = 2, syncState = "SYNCED", owner = "远端改了业主", content = "报修内容").toDto()
                Result.success(
                    PushResponse(listOf(PushResult(opId = op.opId, status = "conflict", server = server)), nextSeq = 2)
                )
            } else {
                retryDeletedAt = op.entityData?.deletedAt
                retryOwner = op.entityData?.owner
                Result.success(appliedResponse(op.opId, 3))
            }
        }
        newEngine(store, prefs, remote).syncNow().getOrThrow()
        assertEquals(222_000L, retryDeletedAt) // 本地删除墓碑优先
        assertEquals("远端改了业主", retryOwner) // 其它字段服务端修改保留
        val t = store.tickets["t1"]!!
        assertEquals(222_000L, t.deletedAt)
        assertEquals("远端改了业主", t.owner)
        assertEquals("SYNCED", t.syncState)
        assertNotNull(t)
    }
}
