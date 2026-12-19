package com.heating.repair.ui.sync

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.heating.repair.data.repo.TicketRepository
import com.heating.repair.data.sync.BindOutcome
import com.heating.repair.data.sync.SyncEngine
import com.heating.repair.data.sync.SyncPrefs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

class SyncViewModel(
    private val engine: SyncEngine,
    private val prefs: SyncPrefs,
    private val repository: TicketRepository
) : ViewModel() {

    val state: StateFlow<SyncPrefs.SyncState> = prefs.state

    var busy by mutableStateOf(false)
        private set
    var message by mutableStateOf<String?>(null)
        private set
    var pendingCount by mutableIntStateOf(0)
        private set

    /** 已提交绑定申请，等待管理员在后台批准 */
    var waitingApproval by mutableStateOf(false)
        private set

    /** 上一次申请被拒绝；下次点击绑定需要带 resubmit=true 重新申请 */
    var needsResubmit by mutableStateOf(false)
        private set

    /** 5 分钟等待超时：申请与密钥都保留，用户可继续查询原申请 */
    var bindTimedOut by mutableStateOf(false)
        private set

    private var bindJob: Job? = null

    init {
        refreshPending()
    }

    fun setEnabled(enabled: Boolean) {
        prefs.setEnabled(enabled)
        if (enabled) syncNow()
    }

    fun setBaseUrl(url: String) {
        prefs.setBaseUrl(url)
    }

    /**
     * 提交绑定申请并等待管理员审批：
     * 同一个 /v1/bind 接口轮询（每 2 秒），客户端只带同一个申请密钥；
     * 管理员批准后下一次轮询直接返回 token。最长等待 5 分钟。
     */
    fun bind(baseUrl: String, operatorName: String) {
        if (baseUrl.isBlank()) {
            message = "先填写 NAS 地址"
            return
        }
        if (operatorName.isBlank()) {
            message = "先填写操作人姓名"
            return
        }
        cancelBindJob()
        val requestKey = prefs.bindRequestKey()
        val resubmit = needsResubmit
        needsResubmit = false
        bindTimedOut = false
        busy = true
        bindJob = viewModelScope.launch {
            val deadline = System.currentTimeMillis() + MAX_BIND_WAIT_MS
            var first = true
            try {
                while (isActive) {
                    val result = engine.bind(
                        baseUrl = baseUrl,
                        operatorName = operatorName,
                        requestKey = requestKey,
                        resubmit = resubmit && first
                    )
                    first = false
                    result.onSuccess { outcome ->
                        when (outcome) {
                            is BindOutcome.Approved -> {
                                busy = false
                                waitingApproval = false
                                bindTimedOut = false
                                message = "绑定成功：${outcome.response.operatorName}"
                                refreshPending()
                                return@launch
                            }
                            BindOutcome.Pending -> {
                                busy = false
                                waitingApproval = true
                            }
                            is BindOutcome.Rejected -> {
                                busy = false
                                waitingApproval = false
                                needsResubmit = true
                                message = outcome.message
                                return@launch
                            }
                        }
                    }.onFailure {
                        message = "绑定申请失败：${it.message}"
                    }
                    if (System.currentTimeMillis() >= deadline) {
                        busy = false
                        waitingApproval = false
                        bindTimedOut = true
                        message = "等待审批超时：申请仍保留，点「继续查询审批」可继续查询原申请"
                        return@launch
                    }
                    delay(POLL_INTERVAL_MS)
                }
            } finally {
                busy = false
            }
        }
    }

    /** 用户取消等待（服务端申请仍保留；再次提交会继续同一个申请） */
    fun cancelBind() {
        cancelBindJob()
        waitingApproval = false
        busy = false
        bindTimedOut = false
        message = "已取消等待；如需绑定请重新提交"
    }

    private fun cancelBindJob() {
        bindJob?.cancel()
        bindJob = null
    }

    fun syncNow() {
        if (!prefs.state.value.paired) {
            message = "还没绑定，先填地址和操作人"
            return
        }
        busy = true
        viewModelScope.launch {
            engine.syncNow()
                .onSuccess { message = it.message }
                .onFailure { message = "同步失败：${it.message}" }
            busy = false
            refreshPending()
        }
    }

    fun unpair() {
        cancelBindJob()
        waitingApproval = false
        busy = false
        needsResubmit = false
        bindTimedOut = false
        prefs.unpair()
        message = "已解除绑定，回到纯离线"
        refreshPending()
    }

    fun consumeMessage() {
        message = null
    }

    private fun refreshPending() {
        viewModelScope.launch {
            pendingCount = runCatching { repository.pendingCount() }.getOrDefault(0)
        }
    }

    private companion object {
        const val POLL_INTERVAL_MS = 2_000L
        const val MAX_BIND_WAIT_MS = 5 * 60 * 1000L
    }
}
