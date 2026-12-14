package com.heating.server

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.sync.Semaphore

/**
 * 变更广播：任何设备 push 成功后，服务端在这里发布新的 seq，
 * 其他设备正在等待的 /v1/wait 长轮询会被立刻唤醒，实现准实时同步。
 */
object ChangeBus {
    val seqFlow = MutableSharedFlow<Long>(extraBufferCapacity = 64, replay = 1)

    /**
     * 同时挂起的长轮询数量上限。
     * 超过上限时立即返回当前 seq，避免大量挂起连接把反向代理/线程池占满。
     */
    val permits = Semaphore(permits = 6)

    fun publish(seq: Long) {
        seqFlow.tryEmit(seq)
    }
}
