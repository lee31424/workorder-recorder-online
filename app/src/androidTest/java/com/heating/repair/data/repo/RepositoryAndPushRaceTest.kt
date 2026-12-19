package com.heating.repair.data.repo

import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.heating.repair.data.db.AppDatabase
import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.data.sync.BindOutcome
import com.heating.repair.data.sync.ChangesResponse
import com.heating.repair.data.sync.PushRequest
import com.heating.repair.data.sync.PushResponse
import com.heating.repair.data.sync.PushResult
import com.heating.repair.data.sync.SyncEngine
import com.heating.repair.data.sync.SyncPrefs
import com.heating.repair.data.sync.SyncRemote
import com.heating.repair.data.sync.SyncStateStore
import com.heating.repair.data.sync.TicketStateDto
import com.heating.repair.model.TicketSource
import com.heating.repair.model.TicketStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.IOException

/** Repository 事务原子性、并发交错、以及真实 Room + SyncEngine 的推送期间编辑场景。 */
@RunWith(AndroidJUnit4::class)
class RepositoryAndPushRaceTest {

    private lateinit var db: AppDatabase
    private lateinit var repo: TicketRepository
    private var now = 1_700_000_000_000L

    private val transactionRunner = object : TransactionRunner {
        override suspend fun <T> run(block: suspend () -> T): T = db.withTransaction { block() }
    }

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), AppDatabase::class.java
        ).allowMainThreadQueries().build()
        repo = TicketRepository(
            ticketDao = db.ticketDao(),
            historyDao = db.historyDao(),
            deviceId = "repo-test-device",
            operatorProvider = { "测试操作人" },
            clock = { now++ },
            transactionRunner = transactionRunner
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun newTicket(id: String, owner: String = "业主") = TicketEntity(
        id = id, community = "测试小区", owner = owner, content = "报修内容",
        createdAt = 1_700_000_000_000L, updatedAt = 1_700_000_000_000L
    )

    private fun snapshotOf(t: TicketEntity, baseRev: Int): String {
        val map = mapOf(
            "community" to t.community, "building" to t.building, "unit" to t.unit, "room" to t.room,
            "owner" to t.owner, "phone" to t.phone, "phone2" to t.phone2, "content" to t.content,
            "status" to t.status.label, "contactNote" to t.contactNote, "assignee" to t.assignee,
            "visitAt" to (t.visitAt?.toString() ?: ""), "resultType" to (t.resultType?.name ?: ""),
            "resultNote" to t.resultNote, "deletedAt" to (t.deletedAt?.toString() ?: ""),
            "_baseRev" to baseRev.toString()
        )
        return Json.encodeToString<Map<String, String>>(map)
    }

    // ---------------- 事务原子性 ----------------

    @Test
    fun createTickets_历史写入失败时工单与历史整体回滚() = runBlocking {
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_create_hist BEFORE INSERT ON ticket_history " +
                "WHEN NEW.ticketId = 'atom-create' BEGIN SELECT RAISE(ABORT, 'boom'); END"
        )
        val failed = runCatching { repo.createTickets(listOf(newTicket("atom-create")), TicketSource.PASTE) }
        assertTrue("历史写入失败应抛异常", failed.isFailure)
        assertNull("工单必须回滚", repo.getTicket("atom-create"))
        assertTrue("历史必须回滚", repo.allHistory().none { it.ticketId == "atom-create" })

        db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_create_hist")
        assertEquals(1, repo.createTickets(listOf(newTicket("atom-create")), TicketSource.PASTE))
        val saved = repo.getTicket("atom-create")!!
        assertEquals(1, saved.rev)
        assertEquals(TicketRepository.SYNC_DIRTY, saved.syncState)
        assertEquals(1, repo.allHistory().count { it.ticketId == "atom-create" && it.action == "CREATE" })
    }

    @Test
    fun setStatus_历史写入失败时工单状态与版本不变() = runBlocking {
        repo.createTickets(listOf(newTicket("atom-status")), TicketSource.PASTE)
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_status_hist BEFORE INSERT ON ticket_history " +
                "WHEN NEW.ticketId = 'atom-status' AND NEW.action = 'STATUS' BEGIN SELECT RAISE(ABORT, 'boom'); END"
        )
        val failed = runCatching { repo.setStatus("atom-status", TicketStatus.DONE) }
        assertTrue(failed.isFailure)
        val afterFailure = repo.getTicket("atom-status")!!
        assertEquals(TicketStatus.UNDONE, afterFailure.status)
        assertEquals(1, afterFailure.rev)
        assertEquals(TicketRepository.SYNC_DIRTY, afterFailure.syncState)
        assertEquals(1, repo.allHistory().count { it.ticketId == "atom-status" })

        db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_status_hist")
        repo.setStatus("atom-status", TicketStatus.DONE)
        val afterSuccess = repo.getTicket("atom-status")!!
        assertEquals(TicketStatus.DONE, afterSuccess.status)
        assertEquals(2, afterSuccess.rev)
        assertEquals(2, repo.allHistory().count { it.ticketId == "atom-status" })
    }

    @Test
    fun saveEdits_历史写入失败时工单字段与版本不变() = runBlocking {
        repo.createTickets(listOf(newTicket("atom-edit")), TicketSource.PASTE)
        val created = repo.getTicket("atom-edit")!!
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_edit_hist BEFORE INSERT ON ticket_history " +
                "WHEN NEW.ticketId = 'atom-edit' AND NEW.action = 'EDIT' BEGIN SELECT RAISE(ABORT, 'boom'); END"
        )
        val failed = runCatching { repo.saveEdits(created, created.copy(owner = "改后业主")) }
        assertTrue(failed.isFailure)
        val afterFailure = repo.getTicket("atom-edit")!!
        assertEquals("业主", afterFailure.owner)
        assertEquals(1, afterFailure.rev)
        assertEquals(1, repo.allHistory().count { it.ticketId == "atom-edit" })

        db.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_edit_hist")
        repo.saveEdits(created, created.copy(owner = "改后业主"))
        val afterSuccess = repo.getTicket("atom-edit")!!
        assertEquals("改后业主", afterSuccess.owner)
        assertEquals(2, afterSuccess.rev)
        assertEquals(2, repo.allHistory().count { it.ticketId == "atom-edit" })
    }

    // ---------------- 并发本地写：不丢更新 ----------------

    @Test
    fun 并发本地写_状态与联系备注同时提交都不丢失() = runBlocking {
        repo.createTickets(listOf(newTicket("conc-local")), TicketSource.PASTE)
        val statusWrite = async(Dispatchers.Default) { repo.setStatus("conc-local", TicketStatus.DONE) }
        val noteWrite = async(Dispatchers.Default) { repo.setContactNote("conc-local", "并发联系备注") }
        statusWrite.await()
        noteWrite.await()
        val t = repo.getTicket("conc-local")!!
        assertEquals(TicketStatus.DONE, t.status)
        assertEquals("并发联系备注", t.contactNote)
        assertEquals("CREATE rev1 + 两次本地写 = rev3", 3, t.rev)
        assertEquals(TicketRepository.SYNC_DIRTY, t.syncState)
        assertEquals(3, repo.allHistory().count { it.ticketId == "conc-local" })
    }

    @Test
    fun 本地写与同步写_同一写互斥内串行执行且两者效果都保留() = runBlocking {
        // 自定义可暂停的事务执行器：sync 写（markSynced）先进入事务并暂停
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var pauseNext = false
        val pausingRunner = object : TransactionRunner {
            override suspend fun <T> run(block: suspend () -> T): T = db.withTransaction {
                if (pauseNext) {
                    pauseNext = false
                    entered.complete(Unit)
                    release.await()
                }
                block()
            }
        }
        val syncRepo = TicketRepository(
            db.ticketDao(), db.historyDao(), "repo-test-device",
            operatorProvider = { "测试操作人" }, clock = { now++ }, transactionRunner = pausingRunner
        )
        repo.createTickets(listOf(newTicket("interleave")), TicketSource.PASTE)
        val syncedTicket = repo.getTicket("interleave")!!
        pauseNext = true
        val syncWrite = async(Dispatchers.Default) {
            // 模拟同步写：把 rev 1 → 2 标为 SYNCED
            syncRepo.markSynced("interleave", 2, snapshotOf(syncedTicket, 2), expectedRev = 1)
        }
        entered.await()
        // 同步写持有写互斥和事务期间，本地用户修改必须等待，不能插入半完成状态
        val localWrite = async(Dispatchers.Default) { syncRepo.setContactNote("interleave", "交错本地备注") }
        delay(120)
        assertFalse("同步写事务未结束前，本地写不能完成", localWrite.isCompleted)
        // 注意：暂停的事务占着 Room 的唯一连接，此时不要在测试线程读库（会等待连接而死锁）
        release.complete(Unit)
        syncWrite.await()
        localWrite.await()
        val finalTicket = repo.getTicket("interleave")!!
        assertEquals("交错本地备注", finalTicket.contactNote) // 本地写没有丢
        assertEquals(3, finalTicket.rev)                    // 同步 rev2 之后本地写 +1
        assertEquals(TicketRepository.SYNC_DIRTY, finalTicket.syncState)
        assertEquals(2, Json.decodeFromString<Map<String, String>>(finalTicket.syncedSnapshot)["_baseRev"]?.toInt())
    }

    // ---------------- 推送期间用户再次编辑：真实 Room + SyncEngine ----------------

    private class TestStateStore : SyncStateStore {
        private val _state = MutableStateFlow(
            SyncPrefs.SyncState(
                enabled = true, baseUrl = "https://sync.test", token = "tok",
                operatorName = "测试操作人", serverId = "srv"
            )
        )
        override val state: StateFlow<SyncPrefs.SyncState> = _state
        override fun saveBind(baseUrl: String, token: String, operatorName: String, serverId: String) { _state.value = _state.value.copy(token = token, operatorName = operatorName) }
        override fun setLastSeq(seq: Long) { _state.value = _state.value.copy(lastSeq = seq) }
        override fun markSynced(at: Long) { _state.value = _state.value.copy(lastSyncAt = at, lastError = "") }
        override fun setError(message: String) { _state.value = _state.value.copy(lastError = message) }
        override fun recordConflicts(ids: List<String>) { _state.value = _state.value.copy(conflictCount = ids.size, conflictIds = ids) }
        override fun clearConflicts() { _state.value = _state.value.copy(conflictCount = 0, conflictIds = emptyList()) }
    }

    private class GatedRemote : SyncRemote {
        val baseRevs = mutableListOf<Int>()
        var onPush: suspend (PushRequest) -> Result<PushResponse> = { Result.failure(IllegalStateException("not set")) }
        override suspend fun push(baseUrl: String, token: String, request: PushRequest): Result<PushResponse> {
            baseRevs += request.ops.single().baseRev
            return onPush(request)
        }
        override suspend fun changes(baseUrl: String, token: String, since: Long, limit: Int): Result<ChangesResponse> =
            Result.success(ChangesResponse(nextSeq = since))
        override suspend fun bind(baseUrl: String, operatorName: String, deviceId: String, deviceName: String, requestKey: String, resubmit: Boolean): Result<BindOutcome> = Result.failure(UnsupportedOperationException())
        override suspend fun waitChange(baseUrl: String, token: String, since: Long, timeoutSec: Int): Result<Long> = Result.success(since)
        override suspend fun ticketState(baseUrl: String, token: String, id: String): Result<TicketStateDto> = Result.success(TicketStateDto(id, true, false))
    }

    @Test
    fun 推送期间用户再次编辑_真实Room中第二次修改保持DIRTY且下轮补推() = runBlocking {
        val prefs = TestStateStore()
        val remote = GatedRemote()
        val engine = SyncEngine(
            repository = repo, prefs = prefs, api = remote, deviceId = "repo-test-device",
            deviceName = "测试机", scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        )
        repo.createTickets(listOf(newTicket("push-race")), TicketSource.PASTE)
        val created = repo.getTicket("push-race")!!
        repo.markSynced("push-race", 1, snapshotOf(created, 1), expectedRev = 1)
        repo.setContactNote("push-race", "第一次本地修改") // rev2 DIRTY; 快照 baseRev=1
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var calls = 0
        remote.onPush = { req ->
            val op = req.ops.single()
            calls++
            if (calls == 1) {
                started.complete(Unit)
                release.await()
                Result.success(PushResponse(listOf(PushResult(op.opId, "applied", newRev = 2)), nextSeq = 1))
            } else {
                Result.success(PushResponse(listOf(PushResult(op.opId, "applied", newRev = op.baseRev + 1)), nextSeq = 1))
            }
        }
        val syncing = async(Dispatchers.Default) { engine.syncNow() }
        started.await()
        // 第一次推送请求尚未返回时，用户再次修改同一工单（真实 Repository 写入）
        repo.setContactNote("push-race", "第二次本地修改")
        val duringPush = repo.getTicket("push-race")!!
        assertEquals(3, duringPush.rev)
        assertEquals("第二次本地修改", duringPush.contactNote)
        assertEquals(TicketRepository.SYNC_DIRTY, duringPush.syncState)
        release.complete(Unit)
        val report = syncing.await().getOrThrow()

        val afterFirst = repo.getTicket("push-race")!!
        assertEquals("第二次本地修改", afterFirst.contactNote)
        assertEquals("第二次修改必须保持 DIRTY", TicketRepository.SYNC_DIRTY, afterFirst.syncState)
        assertEquals("本地 rev 不被旧响应覆盖", 3, afterFirst.rev)
        assertEquals("第一次推送结果不把新修改计为已同步", 0, report.pushed)
        assertEquals("基线快照更新为第一次推送后的 rev2", 2, Json.decodeFromString<Map<String, String>>(afterFirst.syncedSnapshot)["_baseRev"]?.toInt())
        assertEquals("第一次推送的本地历史已同步、第二次仍待同步", 1, repo.pendingHistory().count { it.ticketId == "push-race" && it.detail.contains("第二次本地修改") })

        // 下一轮：baseRev=2 补推第二次修改
        engine.syncNow().getOrThrow()
        assertEquals(listOf(1, 2), remote.baseRevs)
        val finalTicket = repo.getTicket("push-race")!!
        assertEquals("第二次本地修改", finalTicket.contactNote)
        assertEquals(TicketRepository.SYNC_SYNCED, finalTicket.syncState)
        assertEquals(3, finalTicket.rev)
        assertEquals(3, Json.decodeFromString<Map<String, String>>(finalTicket.syncedSnapshot)["_baseRev"]?.toInt())
        assertTrue(repo.pendingHistory().none { it.ticketId == "push-race" })
    }
}
