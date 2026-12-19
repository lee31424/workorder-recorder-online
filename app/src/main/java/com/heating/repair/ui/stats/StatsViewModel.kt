package com.heating.repair.ui.stats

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
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** 统计分组维度 */
enum class StatsDimension(val label: String) {
    COMMUNITY("按小区"),
    BUILDING("按楼栋号"),
    DATE("按日期")
}

/** 日期依据：影响「按日期」分组，也影响日期区间筛选 */
enum class DateBasis(val label: String) {
    CREATED("创建时间"),
    VISIT("上门时间"),
    COMPLETED("完成时间")
}

/** 状态筛选 */
enum class StatusFilter(val label: String) {
    ALL("全部"),
    UNDONE("未完成"),
    DONE("已完成")
}

/** 一组统计结果（含该组的具体工单） */
data class StatGroup(
    val label: String,
    val tickets: List<TicketEntity>
) {
    val total: Int get() = tickets.size
    val undone: Int get() = tickets.count { !it.status.isDone }
    val done: Int get() = tickets.count { it.status.isDone }
}

data class StatsUiState(
    val groups: List<StatGroup> = emptyList(),
    val dimension: StatsDimension = StatsDimension.COMMUNITY,
    val dateBasis: DateBasis = DateBasis.CREATED,
    val statusFilter: StatusFilter = StatusFilter.ALL,
    val selectedCommunities: Set<String> = emptySet(),
    val selectedBuildings: Set<String> = emptySet(),
    val dateFrom: Long? = null,
    val dateTo: Long? = null,
    // 可选筛选项（随数据与已选条件联动）
    val communityOptions: List<String> = emptyList(),
    val buildingOptions: List<String> = emptyList(),
    val totalCount: Int = 0,
    val undoneCount: Int = 0,
    val doneCount: Int = 0,
    val hasFilter: Boolean = false
)

class StatsViewModel(private val repository: TicketRepository) : ViewModel() {

    private val dimension = MutableStateFlow(StatsDimension.COMMUNITY)
    private val dateBasis = MutableStateFlow(DateBasis.CREATED)
    private val statusFilter = MutableStateFlow(StatusFilter.ALL)
    private val selectedCommunities = MutableStateFlow<Set<String>>(emptySet())
    private val selectedBuildings = MutableStateFlow<Set<String>>(emptySet())
    private val dateFrom = MutableStateFlow<Long?>(null)
    private val dateTo = MutableStateFlow<Long?>(null)

    /** 最新一次数据里的「小区 → 楼栋」对应关系，供 toggleCommunity 实时计算可选楼栋（不读旧 uiState） */
    @Volatile
    private var communityBuildings: List<Pair<String, String>> = emptyList()

    val uiState: StateFlow<StatsUiState> = combine(
        repository.observeActive(),
        dimension,
        dateBasis,
        statusFilter,
        selectedCommunities,
        selectedBuildings,
        dateFrom,
        dateTo
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val all = values[0] as List<TicketEntity>
        val dim = values[1] as StatsDimension
        val basis = values[2] as DateBasis
        val status = values[3] as StatusFilter
        val communities = values[4] as Set<String>
        val buildings = values[5] as Set<String>
        val from = values[6] as Long?
        val to = values[7] as Long?

        // 小区选项始终基于全量
        val communityOptions = all.mapNotNull { it.community.takeIf(String::isNotBlank) }
            .distinct().sorted()

        // 楼栋选项：受已选小区限制
        communityBuildings = all.mapNotNull { t ->
            val b = t.building.takeIf(String::isNotBlank) ?: return@mapNotNull null
            t.community to b
        }
        val buildingOptions = all
            .filter { communities.isEmpty() || it.community in communities }
            .mapNotNull { it.building.takeIf(String::isNotBlank) }
            .distinct().sorted()

        val filtered = all.filter { ticket ->
            (communities.isEmpty() || ticket.community in communities) &&
                (buildings.isEmpty() || ticket.building in buildings) &&
                (status == StatusFilter.ALL ||
                    (status == StatusFilter.DONE) == ticket.status.isDone) &&
                inDateRange(ticket, basis, from, to)
        }

        val grouped: Map<String, List<TicketEntity>> = when (dim) {
            StatsDimension.COMMUNITY ->
                filtered.groupBy { it.community.ifBlank { "（未识别小区）" } }
            StatsDimension.BUILDING ->
                filtered.groupBy { buildingLabel(it) }
            StatsDimension.DATE ->
                filtered.groupBy { dateLabel(it, basis) }
        }

        val groups = grouped.map { (label, tickets) ->
            StatGroup(label = label, tickets = tickets.sortedByDescending { it.updatedAt })
        }.sortedWith(
            when (dim) {
                StatsDimension.DATE -> compareByDescending { it.label }
                else -> compareByDescending<StatGroup> { it.total }.thenBy { it.label }
            }
        )

        StatsUiState(
            groups = groups,
            dimension = dim,
            dateBasis = basis,
            statusFilter = status,
            selectedCommunities = communities,
            selectedBuildings = buildings,
            dateFrom = from,
            dateTo = to,
            communityOptions = communityOptions,
            buildingOptions = buildingOptions,
            totalCount = filtered.size,
            undoneCount = filtered.count { !it.status.isDone },
            doneCount = filtered.count { it.status.isDone },
            hasFilter = communities.isNotEmpty() || buildings.isNotEmpty() ||
                from != null || to != null || status != StatusFilter.ALL
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), StatsUiState())

    fun setDimension(value: StatsDimension) = run { dimension.value = value }

    fun setDateBasis(value: DateBasis) = run { dateBasis.value = value }

    fun setStatusFilter(value: StatusFilter) = run { statusFilter.value = value }

    fun toggleCommunity(name: String) {
        val next = selectedCommunities.value.toggle(name)
        selectedCommunities.value = next
        // 小区变化后，清掉不再可选的楼栋（基于最新数据与新的选择，而不是变化前的 uiState）
        val allowed = communityBuildings
            .filter { next.isEmpty() || it.first in next }
            .map { it.second }
            .toSet()
        selectedBuildings.value = selectedBuildings.value.filter { it in allowed }.toSet()
    }

    fun toggleBuilding(name: String) {
        selectedBuildings.value = selectedBuildings.value.toggle(name)
    }

    fun clearCommunities() = run { selectedCommunities.value = emptySet() }

    fun clearBuildings() = run { selectedBuildings.value = emptySet() }

    fun setDateFrom(value: Long?) = run { dateFrom.value = value?.let { startOfDay(it) } }

    fun setDateTo(value: Long?) = run { dateTo.value = value?.let { endOfDay(it) } }

    fun clearDateRange() {
        dateFrom.value = null
        dateTo.value = null
    }

    /** 清空全部筛选条件 */
    fun resetAllFilters() {
        statusFilter.value = StatusFilter.ALL
        selectedCommunities.value = emptySet()
        selectedBuildings.value = emptySet()
        dateFrom.value = null
        dateTo.value = null
    }

    private fun Set<String>.toggle(name: String): Set<String> =
        if (contains(name)) this - name else this + name

    private fun inDateRange(
        ticket: TicketEntity,
        basis: DateBasis,
        from: Long?,
        to: Long?
    ): Boolean {
        if (from == null && to == null) return true
        val timestamp = when (basis) {
            DateBasis.CREATED -> ticket.createdAt
            DateBasis.VISIT -> ticket.visitAt
            DateBasis.COMPLETED -> ticket.completedAt
        } ?: return false
        if (from != null && timestamp < from) return false
        if (to != null && timestamp > to) return false
        return true
    }

    private fun buildingLabel(ticket: TicketEntity): String {
        val building = ticket.building.ifBlank { return "（未识别楼栋）" }
        return if (ticket.community.isNotBlank()) "${ticket.community} $building" else building
    }

    private fun dateLabel(ticket: TicketEntity, basis: DateBasis): String {
        val timestamp = when (basis) {
            DateBasis.CREATED -> ticket.createdAt
            DateBasis.VISIT -> ticket.visitAt
            DateBasis.COMPLETED -> ticket.completedAt
        } ?: return "（未填写）"
        return SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(Date(timestamp))
    }

    private fun startOfDay(timestamp: Long): Long = Calendar.getInstance().apply {
        timeInMillis = timestamp
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun endOfDay(timestamp: Long): Long = Calendar.getInstance().apply {
        timeInMillis = timestamp
        set(Calendar.HOUR_OF_DAY, 23)
        set(Calendar.MINUTE, 59)
        set(Calendar.SECOND, 59)
        set(Calendar.MILLISECOND, 999)
    }.timeInMillis
}
