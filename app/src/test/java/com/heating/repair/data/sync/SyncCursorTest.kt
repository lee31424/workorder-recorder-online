package com.heating.repair.data.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 核查：push 响应里的 seq（PushResponse.nextSeq / PushResult.serverSeq）是否会被 Android
 * 用来推进 lastSeq。结论：不会；lastSeq 只在 pull 的 /v1/changes 响应处理完后由
 * ChangesResponse.nextSeq 推进。这里把这些路径固定成回归测试。
 */
class SyncCursorTest {

    private fun newEngine(store: FakeSyncStore, prefs: FakeSyncStateStore, remote: FakeSyncRemote): SyncEngine =
        SyncEngine(
            repository = store, prefs = prefs, api = remote, deviceId = "dev-1",
            deviceName = "测试机", scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        )

    @Test
    fun `push 响应的 nextSeq 与 serverSeq 不推进 lastSeq push 的 seq 只用于日志之外忽略`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore(pairedState(lastSeq = 0))
        val remote = FakeSyncRemote()
        store.tickets["t1"] = ticket(rev = 1, syncState = "DIRTY")
        remote.pushHandler = { req ->
            val op = req.ops.single()
            Result.success(
                PushResponse(
                    results = listOf(PushResult(op.opId, "applied", newRev = 2, serverSeq = 555)),
                    nextSeq = 999 // 故意远大于 pull 的 nextSeq
                )
            )
        }
        remote.changesHandler = { since ->
            Result.success(ChangesResponse(nextSeq = if (since == 0L) 7L else 12L))
        }
        val engine = newEngine(store, prefs, remote)
        engine.syncNow().getOrThrow()
        // lastSeq 仅来自 /v1/changes 的 nextSeq=7，而不是 push 的 999 / serverSeq 555
        assertEquals(7L, prefs.state.value.lastSeq)
        assertEquals(listOf(0L), remote.changesSinces)

        // /v1/wait 返回的高 seq 只用于比较，也不推进 lastSeq
        remote.waitHandler = { Result.success(999L) }
        assertTrue(engine.waitForChange())
        assertEquals(7L, prefs.state.value.lastSeq)

        // 下一次 pull 仍从 7 开始，不会因为 push/wait 的 999 跳过任何区间
        engine.syncNow().getOrThrow()
        assertEquals(listOf(0L, 7L), remote.changesSinces)
        assertEquals(12L, prefs.state.value.lastSeq) // 这次由 changes.nextSeq=12 推进
    }

    @Test
    fun `只有处理完 pull 的 changes 响应后才以 ChangesResponse nextSeq 推进 lastSeq`() = runBlocking {
        val store = FakeSyncStore()
        val prefs = FakeSyncStateStore(pairedState(lastSeq = 0))
        val remote = FakeSyncRemote()
        val remoteDto = ticket(id = "remote-1", rev = 3, syncState = "SYNCED", owner = "远端业主").toDto()
        remote.changesHandler = { _ ->
            Result.success(ChangesResponse(nextSeq = 42L, tickets = listOf(remoteDto)))
        }
        newEngine(store, prefs, remote).syncNow().getOrThrow()
        val local = store.tickets["remote-1"]
        assertNotNull(local)
        assertEquals("远端业主", local!!.owner)
        assertEquals(42L, prefs.state.value.lastSeq)
    }
}
