package com.heating.server

import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * 核查：push 响应 nextSeq 的读取时机。
 *
 * Db.push 整段在 synchronized(this) 内（commit + currentSeq），且所有 change_seq 写入路径
 * 都只在 push 内、同一把锁下执行。因此两个并发 push 之间不存在「A 提交后、A 读 currentSeq 前
 * B 抢先提交」的窗口。
 *
 * 测试方法：两线程反复同时 push 不同工单；每个响应携带的 nextSeq 必须等于它自己这次请求
 * 最后一个变更的 seq（PushResult.serverSeq）。如果 B 能在 A 的 commit 与 currentSeq 之间插队，
 * A 的 nextSeq 会等于 B 的 seq，断言就会失败。
 */
class PushSequenceConsistencyTest {

    private fun newDb(): Db {
        val path = Files.createTempDirectory("heating-seq-test").resolve("sync.db").toString()
        return Db(path)
    }

    private fun dto(id: String) = TicketDto(
        id = id, community = "序列测试", owner = "业主", content = "报修",
        rev = 1, createdAt = 1_700_000_000_000, updatedAt = 1_700_000_000_500
    )

    private fun opFor(id: String) = PushRequest(
        deviceId = "dev-$id",
        ops = listOf(PushOp(opId = "op-$id", entity = "ticket", id = id, baseRev = 0, entityData = dto(id)))
    )

    @Test
    fun `并发 push 的响应 nextSeq 只等于本次请求自身的 seq`() {
        val db = newDb()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val rounds = 40
            repeat(rounds) { round ->
                val ready = CountDownLatch(2)
                val go = CountDownLatch(1)
                val futures = listOf("A", "B").map { side ->
                    pool.submit<PushResponse> {
                        ready.countDown()
                        go.await(5, TimeUnit.SECONDS)
                        val id = "seq-$round-$side"
                        db.push(opFor(id), "dev-$id")
                    }
                }
                ready.await(5, TimeUnit.SECONDS)
                go.countDown()
                val responses = futures.map { it.get(15, TimeUnit.SECONDS) }
                for ((index, response) in responses.withIndex()) {
                    val result = response.results.single()
                    assertEquals("applied", result.status, "round $round side $index")
                    assertNotNull(result.serverSeq, "round $round side $index")
                    // 若有其它 push 在 A.commit 之后、A.currentSeq() 之前插入，这个等式会失败
                    assertEquals(
                        result.serverSeq, response.nextSeq,
                        "round $round side $index: nextSeq 应等于本次请求自己的最后 seq"
                    )
                }
                val s1 = responses[0].results.single().serverSeq!!
                val s2 = responses[1].results.single().serverSeq!!
                val gap = if (s1 > s2) s1 - s2 else s2 - s1
                assertEquals(1L, gap, "round $round: 两个并发 push 的 seq 相邻")
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `push nextSeq 是全局当前最大 seq 包含更早的其他设备提交`() {
        val db = newDb()
        val b = db.push(opFor("ticket-b"), "dev-B")
        val bSeq = b.results.single().serverSeq!!
        assertEquals(bSeq, b.nextSeq)

        val a = db.push(opFor("ticket-a"), "dev-A")
        val aSeq = a.results.single().serverSeq!!
        assertEquals(aSeq, a.nextSeq)
        assertEquals(bSeq + 1, aSeq)
        // A 的 nextSeq 大于 B 先前的 seq（即：若客户端把 push.nextSeq 当游标，确实可能越过 B 的变更）
        assertEquals(true, a.nextSeq > bSeq)
    }
}
