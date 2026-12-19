package com.heating.repair.ui.list

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.data.repo.TicketRepository
import com.heating.repair.data.sync.SyncPrefs
import com.heating.repair.model.TicketStatus
import com.heating.repair.model.VisitResult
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

/** 列表排序方式 */
enum class TicketSort(val label: String) {
    UPDATED("最近更新"),
    VISIT("上门时间");

    companion object {
        val ordered = listOf(UPDATED, VISIT)
    }
}

data class TicketListUiState(
    val items: List<TicketEntity> = emptyList(),
    val filter: TicketFilter = TicketFilter.UNDONE,
    val query: String = "",
    val community: String? = null,
    val communities: List<String> = emptyList(),
    val sort: TicketSort = TicketSort.UPDATED,
    val activeTotal: Int = 0,
    val undoneCount: Int = 0,
    val archiveCount: Int = 0,
    val loaded: Boolean = false
)

class TicketListViewModel(
    private val repository: TicketRepository,
    private val syncPrefs: SyncPrefs
) : ViewModel() {

    private val query = MutableStateFlow("")
    /** 默认打开「未完成」页签 */
    private val filter = MutableStateFlow(TicketFilter.UNDONE)
    private val communityFilter = MutableStateFlow<String?>(null)
    private val sort = MutableStateFlow(TicketSort.UPDATED)

    /** 用户已查看/确认同步冲突提示 */
    fun dismissConflictNotice() {
        syncPrefs.clearConflicts()
    }

    val uiState: StateFlow<TicketListUiState> = combine(
        repository.observeActive(),
        query,
        filter,
        communityFilter,
        sort
    ) { all, q, currentFilter, community, currentSort ->
        val cutoff = archiveCutoff()
        val archived = all.filter { it.createdAt < cutoff }
        val current = all.filter { it.createdAt >= cutoff }
        val searching = q.isNotBlank()

        // 搜索时跨页签：未完成/已完成/更早工单 全部参与匹配
        val byFilter = when {
            searching -> all
            currentFilter == TicketFilter.UNDONE -> current.filter { !it.status.isDone }
            currentFilter == TicketFilter.DONE -> current.filter { it.status.isDone }
            currentFilter == TicketFilter.ALL -> current
            else -> archived
        }
        val filtered = byFilter.filter { ticket ->
            (community == null || ticket.community == community) && matches(ticket, q)
        }

        val sorted = when (currentSort) {
            TicketSort.UPDATED -> filtered.sortedByDescending { it.updatedAt }
            // 上门时间升序，未填写的排最后
            TicketSort.VISIT -> filtered.sortedWith(
                compareBy<TicketEntity> { it.visitAt == null }
                    .thenBy { it.visitAt ?: Long.MAX_VALUE }
            )
        }

        TicketListUiState(
            items = sorted,
            filter = currentFilter,
            query = q,
            community = community,
            communities = all.mapNotNull { it.community.takeIf(String::isNotBlank) }
                .distinct()
                .sorted(),
            sort = currentSort,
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

    fun setSort(value: TicketSort) {
        sort.value = value
    }

    /** 标记完成并记录处理结果 */
    fun completeWithResult(ticketId: String, result: VisitResult, note: String) {
        viewModelScope.launch { repository.completeWithResult(ticketId, result, note) }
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
