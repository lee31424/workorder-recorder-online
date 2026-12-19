package com.heating.repair.ui.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.heating.repair.data.entity.HistoryEntity
import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.data.repo.TicketRepository
import com.heating.repair.model.TicketStatus
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class TicketDetailViewModel(
    private val repository: TicketRepository,
    private val ticketId: String,
    private val syncEngine: com.heating.repair.data.sync.SyncEngine? = null
) : ViewModel() {

    private val _deletedOnServer = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** 服务端确认这张工单已被删除 */
    val deletedOnServer: kotlinx.coroutines.flow.StateFlow<Boolean> = _deletedOnServer

    /** 打开详情时先问服务端：这张工单还在吗 */
    fun verifyOnServer() {
        val engine = syncEngine ?: return
        viewModelScope.launch {
            val deleted = runCatching { engine.isDeletedOnServer(ticketId) }.getOrNull()
            if (deleted == true) {
                _deletedOnServer.value = true
                // 不把远端删除写成"当前操作人本地删除"：
                // 触发同步，由 pull 应用服务端墓碑（原始删除时间 + 服务端删除历史）。
                runCatching { engine.syncNow() }
            }
        }
    }

    fun dismissDeleted() {
        _deletedOnServer.value = false
    }

    val ticket: StateFlow<TicketEntity?> = repository.observeTicket(ticketId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val history: StateFlow<List<HistoryEntity>> = repository.observeHistory(ticketId)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun save(edited: TicketEntity, onSaved: () -> Unit) {
        viewModelScope.launch {
            val original = repository.getTicket(ticketId)
            if (original != null) {
                repository.saveEdits(original, edited)
            }
            onSaved()
        }
    }

    fun toggleStatus(current: TicketEntity) {
        val next = if (current.status.isDone) TicketStatus.UNDONE else TicketStatus.DONE
        viewModelScope.launch { repository.setStatus(ticketId, next) }
    }

    fun setStatus(status: TicketStatus) {
        viewModelScope.launch { repository.setStatus(ticketId, status) }
    }

    fun saveNote(note: String) {
        viewModelScope.launch { repository.setContactNote(ticketId, note) }
    }

    /** 设置/清除上门时间 */
    fun setVisitAt(visitAt: Long?) {
        viewModelScope.launch { repository.setVisitAt(ticketId, visitAt) }
    }

    /** 标记完成并记录处理结果 */
    fun completeWithResult(result: com.heating.repair.model.VisitResult, note: String) {
        viewModelScope.launch { repository.completeWithResult(ticketId, result, note) }
    }

    fun logCall() {
        viewModelScope.launch { repository.logCall(ticketId) }
    }

    fun delete(onDeleted: () -> Unit) {
        viewModelScope.launch {
            repository.softDelete(ticketId)
            onDeleted()
        }
    }
}
