package com.heating.repair.data.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

/** SyncGate：共享任务独立运行、并发合并、失败/取消后可重新同步。 */
class SyncGateTest {

    private fun newGate(): SyncGate<Int> =
        SyncGate(CoroutineScope(SupervisorJob() + Dispatchers.Default))

    @Test
    fun `并发调用只执行一次并共享同一结果`() = runBlocking {
        val gate = newGate()
        val runs = AtomicInteger(0)
        val started = CompletableDeferred<Unit>()
        val callers = List(8) {
            async(Dispatchers.Default) {
                gate.run {
                    runs.incrementAndGet()
                    started.complete(Unit)
                    delay(200)
                    7
                }
            }
        }
        started.await()
        delay(100)
        val results = callers.map { it.await() }
        assertEquals(1, runs.get())
        assertTrue(results.all { it == 7 })
    }

    @Test
    fun `第一个调用者取消后共享任务继续且其余等待者拿到结果`() = runBlocking {
        val gate = newGate()
        val runs = AtomicInteger(0)
        val started = CompletableDeferred<Unit>()
        val first = launch(Dispatchers.Default) {
            gate.run {
                runs.incrementAndGet()
                started.complete(Unit)
                delay(300)
                11
            }
        }
        started.await()
        val second = async(Dispatchers.Default) {
            gate.run {
                runs.incrementAndGet()
                22
            }
        }
        delay(50)
        first.cancelAndJoin()
        assertEquals(11, second.await())
        assertEquals(1, runs.get())
    }

    @Test
    fun `所有等待者取消后任务仍继续完成且下次调用会重新执行`() = runBlocking {
        val gate = newGate()
        val runs = AtomicInteger(0)
        val started = CompletableDeferred<Unit>()
        val c1 = launch(Dispatchers.Default) { gate.run { runs.incrementAndGet(); started.complete(Unit); delay(200); 1 } }
        val c2 = async(Dispatchers.Default) { gate.run { runs.incrementAndGet(); 2 } }
        started.await()
        delay(30)
        c1.cancelAndJoin()
        c2.cancel()
        // 共享任务在独立 scope 中继续跑完
        delay(350)
        assertEquals(1, runs.get())
        val next = async(Dispatchers.Default) {
            gate.run {
                runs.incrementAndGet()
                99
            }
        }
        assertEquals(99, next.await())
        assertEquals(2, runs.get())
    }

    @Test
    fun `共享任务自身失败后等待者都失败且下一次可以重新同步`() = runBlocking {
        val gate = newGate()
        val runs = AtomicInteger(0)
        val started = CompletableDeferred<Unit>()
        val callers = List(3) {
            async(Dispatchers.Default) {
                runCatching {
                    gate.run {
                        runs.incrementAndGet()
                        started.complete(Unit)
                        delay(120)
                        throw IllegalStateException("boom")
                    }
                }
            }
        }
        started.await()
        delay(30)
        val results = callers.map { it.await() }
        assertTrue(results.all { it.isFailure })
        assertEquals(1, runs.get())

        val again = async(Dispatchers.Default) {
            gate.run {
                runs.incrementAndGet()
                5
            }
        }
        assertEquals(5, again.await())
        assertEquals(2, runs.get())
    }

    @Test
    fun `任务完成后再调用会启动新一轮`() = runBlocking {
        val gate = newGate()
        val runs = AtomicInteger(0)
        val first = gate.run { runs.incrementAndGet(); 1 }
        val second = gate.run { runs.incrementAndGet(); 2 }
        assertEquals(1, first)
        assertEquals(2, second)
        assertEquals(2, runs.get())
    }

    /**
     * 旧任务完成后的清理回调不能清掉新任务的引用：
     * 任务1快速完成后，任务2在跑时第三个调用必须复用任务2而不是启动任务3。
     */
    @Test
    fun `旧任务完成不会误清新任务的引用`() = runBlocking {
        repeat(20) { round ->
            val gate = newGate()
            val runs = AtomicInteger(0)
            val task2Started = CompletableDeferred<Unit>()
            val r1 = gate.run { runs.incrementAndGet(); 1 }
            assertEquals(1, r1)
            val second = async(Dispatchers.Default) {
                gate.run {
                    runs.incrementAndGet()
                    task2Started.complete(Unit)
                    delay(80)
                    2
                }
            }
            task2Started.await()
            val third = async(Dispatchers.Default) {
                gate.run {
                    runs.incrementAndGet()
                    3
                }
            }
            assertEquals(2, second.await())
            assertEquals(2, third.await())
            assertEquals("round $round", 2, runs.get())
        }
    }
}
