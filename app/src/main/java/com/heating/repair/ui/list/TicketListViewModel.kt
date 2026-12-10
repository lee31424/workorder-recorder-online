package com.heating.repair.ui.list

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.data.repo.TicketRepository
import com.heating.repair.model.TicketStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Calendar

/** 列表页的四个页签，顺序固定：未完成 - 已完成 - 全部 - 更早工单 */
enum class TicketFilter(val label: String) {
    UNDONE("未完成"),
    DONE("已完成"),
    ALL("全部"),
    ARCHIVE("更早工单");

    companion object {
        val ordered = listOf(UNDONE, DONE, ALL, ARCHIVE)
    }
}

data class TicketListUiState(
    val items: List<TicketEntity> = emptyList(),
    val filter: TicketFilter = TicketFilter.UNDONE,
    val query: String = "",
    val community: String? = null,
    val communities: List<String> = emptyList(),
    val activeTotal: Int = 0,
    val undoneCount: Int = 0,
    val archiveCount: Int = 0,
    val loaded: Boolean = false
)

class TicketListViewModel(private val repository: TicketRepository) : ViewModel() {

    private val query = MutableStateFlow("")
    /** 默认打开「未完成」页签 */
    private val filter = MutableStateFlow(TicketFilter.UNDONE)
    private val communityFilter = MutableStateFlow<String?>(null)

    val uiState: StateFlow<TicketListUiState> = combine(
        repository.observeActive(),
        query,
        filter,
        communityFilter
    ) { all, q, currentFilter, community ->
        val cutoff = archiveCutoff()
        val archived = all.filter { it.createdAt < cutoff }
        val current = all.filter { it.createdAt >= cutoff }

        val byFilter = when (currentFilter) {
            TicketFilter.UNDONE -> current.filter { !it.status.isDone }
            TicketFilter.DONE -> current.filter { it.status.isDone }
            TicketFilter.ALL -> current
            TicketFilter.ARCHIVE -> archived
        }
        val filtered = byFilter.filter { ticket ->
            (community == null || ticket.community == community) && matches(ticket, q)
        }

        TicketListUiState(
            items = filtered,
            filter = currentFilter,
            query = q,
            community = community,
            communities = all.mapNotNull { it.community.takeIf(String::isNotBlank) }
                .distinct()
                .sorted(),
            activeTotal = current.size,
            undoneCount = current.count { !it.status.isDone },
            archiveCount = archived.size,
            loaded = true
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TicketListUiState())

    fun setQuery(value: String) {
        query.value = value
    }

    fun setFilter(value: TicketFilter) {
        filter.value = value
    }

    fun setCommunityFilter(value: String?) {
        communityFilter.value = value
    }

    fun setStatus(ticketId: String, status: TicketStatus) {
        viewModelScope.launch { repository.setStatus(ticketId, status) }
    }

    fun delete(ticketId: String) {
        viewModelScope.launch { repository.softDelete(ticketId) }
    }

    fun deleteMany(ticketIds: Set<String>) {
        if (ticketIds.isEmpty()) return
        viewModelScope.launch {
            ticketIds.forEach { repository.softDelete(it) }
        }
    }

    private fun matches(ticket: TicketEntity, rawQuery: String): Boolean {
        val keyword = rawQuery.trim()
        if (keyword.isEmpty()) return true
        return listOf(
            ticket.community,
            ticket.building,
            ticket.unit,
            ticket.room,
            ticket.owner,
            ticket.phone,
            ticket.phone2,
            ticket.content,
            ticket.contactNote,
            ticket.assignee
        ).any { it.contains(keyword, ignoreCase = true) }
    }

    /** 早于 4 个月的工单归入「更早工单」 */
    private fun archiveCutoff(): Long {
        val calendar = Calendar.getInstance()
        calendar.add(Calendar.MONTH, -4)
        return calendar.timeInMillis
    }
}
