package com.heating.repair.data.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicReference

/**
 * 共享任务闸门：同一时刻只允许一个共享任务在跑（例如同步）。
 *
 * - 共享任务在独立 scope 中启动，**不依附任何调用者的生命周期**；
 *   第一个调用者取消只取消它自己的等待，任务继续执行，其余等待者照常拿到结果。
 * - 所有等待者都取消时任务仍会跑完，结果丢弃；下一次调用在任务结束后发起新任务。
 * - 任务失败/取消后，inFlight 会按「任务身份」清理（compareAndSet），
 *   旧任务的完成回调不会误清新任务的引用；下一次调用可以正常重启。
 */
class SyncGate<T : Any>(private val scope: CoroutineScope) {

    private val mutex = Mutex()
    private val inFlight = AtomicReference<Deferred<T>?>(null)

    suspend fun run(block: suspend () -> T): T {
        val job = mutex.withLock {
            val current = inFlight.get()
            if (current != null && !current.isCompleted) {
                current
            } else {
                val created = scope.async { block() }
                inFlight.set(created)
                created.invokeOnCompletion {
                    // 必须校验任务身份：只有引用仍是这个任务时才清空
                    inFlight.compareAndSet(created, null)
                }
                created
            }
        }
        return job.await()
    }
}
