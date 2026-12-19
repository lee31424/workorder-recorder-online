package com.heating.server

import java.nio.file.Files
import java.sql.DriverManager
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * 服务端真实 SQLite：push 并发 / 幂等 / 版本 / 历史去重 / 事务原子性 / 删除恢复历史。
 * 每个测试用独立临时数据库文件，不接触 NAS 数据。
 */
class PushConsistencyTest {

    private fun newDb(): Pair<Db, String> {
        val path = Files.createTempDirectory("heating-push-test").resolve("sync.db").toString()
        return Db(path) to path
    }

    private fun sqlInt(path: String, sql: String): Int =
        DriverManager.getConnection("jdbc:sqlite:$path").use { c ->
            c.createStatement().use { st ->
                st.executeQuery(sql).use { rs -> if (rs.next()) rs.getInt(1) else 0 }
            }
        }

    private fun exec(path: String, sql: String) {
        DriverManager.getConnection("jdbc:sqlite:$path").use { c ->
            c.createStatement().use { st -> st.execute(sql) }
        }
    }

    private fun dto(id: String, owner: String = "业主", rev: Int = 1, deletedAt: Long? = null) = TicketDto(
        id = id, community = "测试小区", owner = owner, content = "报修内容",
        status = "未完成", deletedAt = deletedAt, rev = rev,
        createdAt = 1_700_000_000_000, updatedAt = 1_700_000_000_500
    )

    private fun hist(id: String, ticketId: String = "t1", operatorName: String = "操作人甲", action: String = "EDIT", createdAt: Long = 1_700_000_003_000, deviceId: String = "dev-A") =
        HistoryDto(
            id = id, ticketId = ticketId, operator = operatorName, action = action,
            detail = "历史-$id", deviceId = deviceId, createdAt = createdAt
        )

    private fun push(
        db: Db, deviceId: String, opId: String, id: String, baseRev: Int, ticket: TicketDto?,
        history: List<HistoryDto> = emptyList()
    ): PushResponse = db.push(
        PushRequest(
            deviceId = deviceId,
            ops = listOf(PushOp(opId = opId, entity = "ticket", id = id, baseRev = baseRev, entityData = ticket, history = history))
        ),
        deviceId
    )

    @Test
    fun `同一工单并发 push 只有一个成功 另一个冲突 不丢版本`() {
        val (db, path) = newDb()
        val pool = Executors.newFixedThreadPool(2)
        val ready = CountDownLatch(2)
        val go = CountDownLatch(1)
        try {
            val futures = listOf("dev-A", "dev-B").map { dev ->
                pool.submit<PushResponse> {
                    ready.countDown()
                    go.await(5, TimeUnit.SECONDS)
                    push(db, dev, UUID.randomUUID().toString(), "t1", 0, dto("t1", owner = "来自$dev"))
                }
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            go.countDown()
            val responses = futures.map { it.get(15, TimeUnit.SECONDS) }
            val statuses = responses.flatMap { it.results }.map { it.status }.sorted()
            assertEquals(listOf("applied", "conflict"), statuses)
            val applied = responses.flatMap { it.results }.single { it.status == "applied" }
            val conflict = responses.flatMap { it.results }.single { it.status == "conflict" }
            assertEquals(1, applied.newRev)
            assertNotNull(conflict.server)
            assertEquals(1, conflict.server!!.rev)
            assertEquals(1, sqlInt(path, "SELECT rev FROM tickets WHERE id='t1'"))
            assertEquals(1, sqlInt(path, "SELECT COUNT(*) FROM change_seq WHERE entity='ticket' AND entity_id='t1'"))
            val ticket = db.changes(0, 100).tickets.single { it.id == "t1" }
            val winner = applied.opId
            assertEquals(1, ticket.rev)
            // 只有一个获胜设备写入；冲突一方没有覆盖
            assertTrue(ticket.deviceId == "dev-A" || ticket.deviceId == "dev-B")
            assertTrue(winner.isNotBlank())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `相同 opId 重复 push 是幂等 duplicate 不重复写工单或历史`() {
        val (db, path) = newDb()
        val opId = "op-idem-1"
        val first = push(db, "dev-A", opId, "t1", 0, dto("t1"), listOf(hist("h1")))
        assertEquals("applied", first.results.single().status)
        assertEquals(1, first.results.single().newRev)
        val seq1 = db.currentSeq()

        val second = push(db, "dev-A", opId, "t1", 0, dto("t1", owner = "重复变了"), listOf(hist("h1"), hist("h2")))
        assertEquals("duplicate", second.results.single().status)
        assertEquals(null, second.results.single().newRev)
        assertEquals(1, sqlInt(path, "SELECT rev FROM tickets WHERE id='t1'"))
        assertEquals(1, sqlInt(path, "SELECT COUNT(*) FROM tickets WHERE id='t1' AND owner='业主'"))
        assertEquals(1, sqlInt(path, "SELECT COUNT(*) FROM ticket_history WHERE id='h1'"))
        assertEquals(0, sqlInt(path, "SELECT COUNT(*) FROM ticket_history WHERE id='h2'"))
        assertEquals(1, sqlInt(path, "SELECT COUNT(*) FROM op_log WHERE op_id='$opId'"))
        assertEquals(seq1, db.currentSeq())
    }

    @Test
    fun `冲突时 rev 不递增 用服务端最新版本重试后 rev 正确递增`() {
        val (db, path) = newDb()
        assertEquals("applied", push(db, "dev-A", "op-1", "t1", 0, dto("t1", owner = "初始")).results.single().status)

        val conflict = push(db, "dev-B", "op-2", "t1", 0, dto("t1", owner = "过期基线修改"))
        val c = conflict.results.single()
        assertEquals("conflict", c.status)
        assertEquals(1, c.newRev)
        assertEquals(1, c.server?.rev)
        assertEquals(1, sqlInt(path, "SELECT rev FROM tickets WHERE id='t1'"))
        assertEquals(1, sqlInt(path, "SELECT COUNT(*) FROM tickets WHERE id='t1' AND owner='初始'"))

        val retry = push(db, "dev-B", "op-3", "t1", 1, dto("t1", owner = "正确重试", rev = 1))
        val r = retry.results.single()
        assertEquals("applied", r.status)
        assertEquals(2, r.newRev)
        assertEquals(2, sqlInt(path, "SELECT rev FROM tickets WHERE id='t1'"))
        assertEquals("正确重试", db.changes(0, 100).tickets.single { it.id == "t1" }.owner)
        assertEquals(2, sqlInt(path, "SELECT COUNT(*) FROM change_seq WHERE entity='ticket' AND entity_id='t1'"))
    }

    @Test
    fun `历史按 ID 去重 重复提交同一批历史不新增行也不新增历史变更序列`() {
        val (db, path) = newDb()
        assertEquals("applied", push(db, "dev-A", "op-1", "t1", 0, dto("t1"), listOf(hist("h1"), hist("h2"))).results.single().status)
        assertEquals(2, sqlInt(path, "SELECT COUNT(*) FROM ticket_history"))
        assertEquals(2, sqlInt(path, "SELECT COUNT(*) FROM change_seq WHERE entity='history'"))

        // 新 op 带着同一批历史 h1,h2 + 新历史 h3（baseRev=1，正常 applied）
        val second = push(db, "dev-A", "op-2", "t1", 1, dto("t1", rev = 1), listOf(hist("h1"), hist("h2"), hist("h3")))
        assertEquals("applied", second.results.single().status)
        assertEquals(3, sqlInt(path, "SELECT COUNT(*) FROM ticket_history"))
        assertEquals(1, sqlInt(path, "SELECT COUNT(*) FROM ticket_history WHERE id='h1'"))
        assertEquals(1, sqlInt(path, "SELECT COUNT(*) FROM ticket_history WHERE id='h2'"))
        assertEquals(1, sqlInt(path, "SELECT COUNT(*) FROM ticket_history WHERE id='h3'"))
        // 被去重跳过的 h1/h2 不应再产生新的历史变更序列（只有 h3 新增）
        assertEquals(3, sqlInt(path, "SELECT COUNT(*) FROM change_seq WHERE entity='history'"))
    }

    @Test
    fun `新建工单时历史写入失败 工单 历史 操作日志 变更序列全部回滚`() {
        val (db, path) = newDb()
        exec(path, "CREATE TRIGGER fail_hist BEFORE INSERT ON ticket_history WHEN NEW.id='h-boom' BEGIN SELECT RAISE(ABORT,'boom'); END")
        val failed = runCatching {
            push(db, "dev-A", "op-fail-new", "t1", 0, dto("t1"), listOf(hist("h-ok"), hist("h-boom")))
        }
        assertTrue(failed.isFailure)
        assertEquals(0, sqlInt(path, "SELECT COUNT(*) FROM tickets WHERE id='t1'"))
        assertEquals(0, sqlInt(path, "SELECT COUNT(*) FROM ticket_history"))
        assertEquals(0, sqlInt(path, "SELECT COUNT(*) FROM op_log WHERE op_id='op-fail-new'"))
        assertEquals(0, sqlInt(path, "SELECT COUNT(*) FROM change_seq"))
    }

    @Test
    fun `已有工单更新时历史写入失败 工单字段 rev 与变更序列完整回滚`() {
        val (db, path) = newDb()
        assertEquals("applied", push(db, "dev-A", "op-1", "t1", 0, dto("t1", owner = "原业主")).results.single().status)
        val seqBefore = db.currentSeq()
        exec(path, "CREATE TRIGGER fail_hist BEFORE INSERT ON ticket_history WHEN NEW.id='h-boom2' BEGIN SELECT RAISE(ABORT,'boom'); END")
        val failed = runCatching {
            push(db, "dev-A", "op-fail-update", "t1", 1, dto("t1", owner = "改坏了", rev = 1), listOf(hist("h-boom2")))
        }
        assertTrue(failed.isFailure)
        assertEquals(1, sqlInt(path, "SELECT rev FROM tickets WHERE id='t1'"))
        assertEquals(1, sqlInt(path, "SELECT COUNT(*) FROM tickets WHERE id='t1' AND owner='原业主'"))
        assertEquals(0, sqlInt(path, "SELECT COUNT(*) FROM op_log WHERE op_id='op-fail-update'"))
        assertEquals(seqBefore, db.currentSeq())
    }

    @Test
    fun `同一请求多个 op 中途失败时前面的 op 也整体回滚`() {
        val (db, path) = newDb()
        exec(path, "CREATE TRIGGER fail_hist BEFORE INSERT ON ticket_history WHEN NEW.id='h-boom' BEGIN SELECT RAISE(ABORT,'boom'); END")
        val request = PushRequest(
            deviceId = "dev-A",
            ops = listOf(
                PushOp(opId = "op-first", entity = "ticket", id = "t1", baseRev = 0, entityData = dto("t1")),
                PushOp(opId = "op-second", entity = "ticket", id = "t2", baseRev = 0, entityData = dto("t2"), history = listOf(hist("h-boom", ticketId = "t2")))
            )
        )
        assertFailsWith<Throwable> { db.push(request, "dev-A") }
        assertEquals(0, sqlInt(path, "SELECT COUNT(*) FROM tickets"))
        assertEquals(0, sqlInt(path, "SELECT COUNT(*) FROM op_log"))
        assertEquals(0, sqlInt(path, "SELECT COUNT(*) FROM change_seq"))
    }

    @Test
    fun `删除与恢复的服务端历史保留原始操作人与时间`() {
        val (db, path) = newDb()
        assertEquals("applied", push(db, "dev-A", "op-create", "t1", 0, dto("t1"), listOf(hist("h-create", operatorName = "创建人", action = "CREATE", createdAt = 1_700_000_001_000))).results.single().status)

        val deletedDto = dto("t1", deletedAt = 1_700_000_111_000)
        val del = push(db, "dev-B", "op-delete", "t1", 1, deletedDto, listOf(hist("h-delete", operatorName = "删除人", action = "DELETE", createdAt = 1_700_000_111_000, deviceId = "dev-B")))
        assertEquals("applied", del.results.single().status)
        assertEquals(2, del.results.single().newRev)

        val restoredDto = dto("t1", deletedAt = null)
        val res = push(db, "dev-C", "op-restore", "t1", 2, restoredDto, listOf(hist("h-restore", operatorName = "恢复人", action = "RESTORE", createdAt = 1_700_000_222_000, deviceId = "dev-C")))
        assertEquals("applied", res.results.single().status)
        assertEquals(3, res.results.single().newRev)

        val changes = db.changes(0, 100)
        val ticket = changes.tickets.single { it.id == "t1" }
        assertEquals(null, ticket.deletedAt)
        assertEquals(3, ticket.rev)
        val byId = changes.history.associateBy { it.id }
        assertEquals("删除人", byId["h-delete"]?.operator)
        assertEquals("DELETE", byId["h-delete"]?.action)
        assertEquals(1_700_000_111_000, byId["h-delete"]?.createdAt)
        assertEquals("dev-B", byId["h-delete"]?.deviceId)
        assertEquals("恢复人", byId["h-restore"]?.operator)
        assertEquals("RESTORE", byId["h-restore"]?.action)
        assertEquals(1_700_000_222_000, byId["h-restore"]?.createdAt)
        assertEquals("dev-C", byId["h-restore"]?.deviceId)
        assertEquals("创建人", byId["h-create"]?.operator)
        assertEquals(1_700_000_001_000, byId["h-create"]?.createdAt)
        // 三次 applied 写入了 3 条历史 + 3 条 ticket 变更序列（历史变更序列共 3）
        assertEquals(3, sqlInt(path, "SELECT COUNT(*) FROM change_seq WHERE entity='history'"))
    }
}
