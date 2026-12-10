package com.heating.repair.ui.sync

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.heating.repair.data.repo.TicketRepository
import com.heating.repair.data.sync.SyncEngine
import com.heating.repair.data.sync.SyncPrefs
import kotlinx.coroutines.flow.StateFlow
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

    /** 绑定操作人（取代配对码）：手动填姓名即可 */
    fun bind(baseUrl: String, operatorName: String) {
        if (baseUrl.isBlank()) {
            message = "先填写 NAS 地址"
            return
        }
        if (operatorName.isBlank()) {
            message = "先填写操作人姓名"
            return
        }
        busy = true
        viewModelScope.launch {
            engine.bind(baseUrl, operatorName)
                .onSuccess { message = "绑定成功：${it.operatorName}" }
                .onFailure { message = "绑定失败：${it.message}" }
            busy = false
            refreshPending()
        }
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
}
