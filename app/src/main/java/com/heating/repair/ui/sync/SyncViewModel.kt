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

    fun pair(baseUrl: String, code: String) {
        if (baseUrl.isBlank()) {
            message = "先填写 NAS 地址"
            return
        }
        if (code.isBlank()) {
            message = "先填写 6 位配对码"
            return
        }
        busy = true
        viewModelScope.launch {
            engine.pair(baseUrl, code)
                .onSuccess { message = "配对成功：${it.accountName}" }
                .onFailure { message = "配对失败：${it.message}" }
            busy = false
            refreshPending()
        }
    }

    fun syncNow() {
        if (!prefs.state.value.paired) {
            message = "还没配对，先填地址和配对码"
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
        message = "已解除配对，回到纯离线"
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
