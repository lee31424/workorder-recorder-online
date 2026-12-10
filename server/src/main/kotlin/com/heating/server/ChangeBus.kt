package com.heating.server

import kotlinx.coroutines.flow.MutableSharedFlow

/**
 * 变更广播：任何设备 push 成功后，服务端在这里发布新的 seq，
 * 其他设备正在等待的 /v1/wait 长轮询会被立刻唤醒，实现准实时同步。
 */
object ChangeBus {
    val seqFlow = MutableSharedFlow<Long>(extraBufferCapacity = 64, replay = 1)

    fun publish(seq: Long) {
        seqFlow.tryEmit(seq)
    }
}
