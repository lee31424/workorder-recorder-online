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
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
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

/** 首页搜索框提示文字：单行显示，不再包含「描述」；实际搜索仍会匹配报修内容 ticket.content */
const val TICKET_SEARCH_PLACEHOLDER = "搜索小区/房号/姓名/电话"

/**
 * 首页的全部筛选条件（搜索词 / 页签 / 小区 / 楼栋 / 排序）。
 * 与列表滚动位置完全无关：顶部折叠、展开、旋转、返回页面都不会改动它。
 */
data class TicketListCriteria(
    val filter: TicketFilter = TicketFilter.UNDONE,
    val query: String = "",
    val community: String? = null,
    /** 仅当 community != null 时有效；null = 全部楼栋 */
    val building: String? = null,
    val sort: TicketSort = TicketSort.UPDATED
)

/**
 * 筛选条件的唯一可变状态持有者（纯 Kotlin，无 Android 依赖，JVM 可直接单测）。
 *
 * 联动规则：
 * - 切换小区（值真的变化）→ 楼栋自动重置为「全部楼栋」（null）
 * - 未选择具体小区时不能选楼栋（保持 null），避免不同小区的同名楼栋混在一起
 * - 其它条件（搜索、页签、排序）互不覆盖
 */
class TicketListFilterState {
    private val _criteria = MutableStateFlow(TicketListCriteria())
    val criteria: StateFlow<TicketListCriteria> = _criteria.asStateFlow()

    fun setQuery(value: String) {
        _criteria.update { it.copy(query = value) }
    }

    fun setFilter(value: TicketFilter) {
        _criteria.update { it.copy(filter = value) }
    }

    fun setSort(value: TicketSort) {
        _criteria.update { it.copy(sort = value) }
    }

    fun setCommunity(value: String?) {
        _criteria.update { current ->
            if (current.community == value) current
            else current.copy(community = value, building = null)
        }
    }

    fun setBuilding(value: String?) {
        _criteria.update { current ->
            if (current.community == null) current else current.copy(building = value)
        }
    }
}

data class TicketListUiState(
    val items: List<TicketEntity> = emptyList(),
    val filter: TicketFilter = TicketFilter.UNDONE,
    val query: String = "",
    val community: String? = null,
    /** 生效的楼栋筛选；null = 全部楼栋（未选小区、或原楼栋已不存在） */
    val building: String? = null,
    /** 当前页签（搜索时为全部工单）所选小区下的楼栋选项：已归类为「x号楼」、去重、自然排序 */
    val buildings: List<String> = emptyList(),
    val communities: List<String> = emptyList(),
    val sort: TicketSort = TicketSort.UPDATED,
    val activeTotal: Int = 0,
    val undoneCount: Int = 0,
    val archiveCount: Int = 0,
    val loaded: Boolean = false
)

private val BUILDING_PURE_NUMBER = Regex("^[0-9０-９]+$")
private val BUILDING_NUMBER_WITH_SUFFIX = Regex("^([0-9０-９]+)\\s*号楼$")

/**
 * 楼栋号归类：纯数字（如「3」「03」「３」）和数字后带「号楼」（如「3号楼」「3 号楼」）
 * 都归为同一类，统一显示为「x号楼」（去前导零、全角转半角）；
 * 其它楼栋名（A栋、7栋、3单元、1、2号楼、无 等）保持原样，只去掉首尾空白。
 */
internal fun canonicalBuildingName(raw: String): String {
    val name = raw.trim()
    if (name.isEmpty()) return ""
    val digits = when {
        BUILDING_PURE_NUMBER.matches(name) -> name
        else -> BUILDING_NUMBER_WITH_SUFFIX.matchEntire(name)?.groupValues?.get(1) ?: return name
    }
    val ascii = buildString(digits.length) {
        digits.forEach { ch -> append(if (ch in '０'..'９') ('0' + (ch - '０')) else ch) }
    }
    val number = ascii.trimStart('0').ifEmpty { "0" }
    return "${number}号楼"
}

/**
 * 从给定工单池（当前页签/搜索范围）中提取某小区的楼栋：
 * 纯数字与「x号楼」归并为一类、去重、忽略空楼栋，按自然数字排序。
 */
internal fun buildingsOf(pool: List<TicketEntity>, community: String?): List<String> {
    if (community == null) return emptyList()
    return pool.asSequence()
        .filter { it.community == community }
        .map { canonicalBuildingName(it.building) }
        .filter { it.isNotEmpty() }
        .distinct()
        .sortedWith(BuildingNameOrder)
        .toList()
}

/**
 * 楼栋名自然排序：连续数字按数值比较（1号楼 < 2号楼 < 3号楼 < 10号楼），
 * 其它字符按 Unicode 顺序；没有数字 / 混合命名（A栋、3单元、1、2号楼、无 等）也能稳定排序。
 */
internal object BuildingNameOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        // 全角数字先转半角，避免「１２栋」按 Unicode 码点排到字母后面
        val left = normalizeWidth(a.trim())
        val right = normalizeWidth(b.trim())
        var i = 0
        var j = 0
        while (i < left.length && j < right.length) {
            val lc = left[i]
            val rc = right[j]
            if (lc.isDigit() && rc.isDigit()) {
                val li = i
                while (i < left.length && left[i].isDigit()) i++
                val rj = j
                while (j < right.length && right[j].isDigit()) j++
                val ln = numericKey(left.substring(li, i))
                val rn = numericKey(right.substring(rj, j))
                if (ln.length != rn.length) return ln.length - rn.length
                val cmp = ln.compareTo(rn)
                if (cmp != 0) return cmp
            } else {
                if (lc != rc) return lc.compareTo(rc)
                i++
                j++
            }
        }
        val remaining = (left.length - i) - (right.length - j)
        if (remaining != 0) return remaining
        // 自然比较相等的（例如「1号楼」与「01号楼」）用原字符串兜底，保证确定性
        return left.compareTo(right)
    }

    /** 数字串规范成无前导零的 ASCII 数字串（兼容全角数字） */
    private fun numericKey(run: String): String =
        run.map { it.digitToInt().toString() }.joinToString("").trimStart('0').ifEmpty { "0" }

    private fun normalizeWidth(value: String): String = buildString(value.length) {
        value.forEach { ch ->
            if (ch in '０'..'９') append('0' + (ch - '０')) else append(ch)
        }
    }
}

/** 纯函数：按全部条件过滤 + 排序，并给出当前小区可选楼栋与各类计数（可 JVM 单测） */
internal data class TicketListResult(
    val items: List<TicketEntity>,
    val buildings: List<String>,
    val building: String?,
    val activeTotal: Int,
    val undoneCount: Int,
    val archiveCount: Int
)

internal fun filterAndSortTickets(
    all: List<TicketEntity>,
    criteria: TicketListCriteria,
    cutoff: Long
): TicketListResult {
    val archived = all.filter { it.createdAt < cutoff }
    val current = all.filter { it.createdAt >= cutoff }
    val searching = criteria.query.isNotBlank()

    // 搜索时跨页签：未完成/已完成/更早工单 全部参与匹配
    val byFilter = when {
        searching -> all
        criteria.filter == TicketFilter.UNDONE -> current.filter { !it.status.isDone }
        criteria.filter == TicketFilter.DONE -> current.filter { it.status.isDone }
        criteria.filter == TicketFilter.ALL -> current
        else -> archived
    }

    // 楼栋选项跟随当前页签（未完成/已完成/全部/更早）的实际工单；搜索时是跨页签的全部工单。
    // 纯数字与「x号楼」归为一类；所选楼栋在当前页签/小区不存在时按「全部楼栋」处理，不出现永远为空的筛选
    val buildings = buildingsOf(byFilter, criteria.community)
    val building = criteria.building
        ?.let(::canonicalBuildingName)
        ?.takeIf { it.isNotEmpty() && it in buildings }
    val filtered = byFilter.filter { ticket ->
        (criteria.community == null || ticket.community == criteria.community) &&
            (building == null || canonicalBuildingName(ticket.building) == building) &&
            ticketMatchesQuery(ticket, criteria.query)
    }

    val sorted = when (criteria.sort) {
        TicketSort.UPDATED -> filtered.sortedByDescending { it.updatedAt }
        // 上门时间升序，未填写的排最后
        TicketSort.VISIT -> filtered.sortedWith(
            compareBy<TicketEntity> { it.visitAt == null }
                .thenBy { it.visitAt ?: Long.MAX_VALUE }
        )
    }

    return TicketListResult(
        items = sorted,
        buildings = buildings,
        building = building,
        activeTotal = current.size,
        undoneCount = current.count { !it.status.isDone },
        archiveCount = archived.size
    )
}

/** 搜索匹配：小区/楼栋/单元/房号/姓名/电话/电话2/报修内容/联系备注/处理人（提示文案改了但能力不变，仍含报修内容） */
internal fun ticketMatchesQuery(ticket: TicketEntity, rawQuery: String): Boolean {
    val keyword = rawQuery.trim()
    if (keyword.isEmpty()) return true
    return listOf(
        ticket.community,
        ticket.building,
        canonicalBuildingName(ticket.building),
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

class TicketListViewModel(
    private val repository: TicketRepository,
    private val syncPrefs: SyncPrefs
) : ViewModel() {

    private val filters = TicketListFilterState()

    /** 当前筛选条件（只读）；与列表滚动折叠无关 */
    val criteria: StateFlow<TicketListCriteria> = filters.criteria

    /** 用户已查看/确认同步冲突提示 */
    fun dismissConflictNotice() {
        syncPrefs.clearConflicts()
    }

    val uiState: StateFlow<TicketListUiState> = combine(
        repository.observeActive(),
        filters.criteria
    ) { all, current ->
        val result = filterAndSortTickets(all, current, archiveCutoff())
        TicketListUiState(
            items = result.items,
            filter = current.filter,
            query = current.query,
            community = current.community,
            building = result.building,
            buildings = result.buildings,
            communities = all.mapNotNull { it.community.takeIf(String::isNotBlank) }
                .distinct()
                .sorted(),
            sort = current.sort,
            activeTotal = result.activeTotal,
            undoneCount = result.undoneCount,
            archiveCount = result.archiveCount,
            loaded = true
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TicketListUiState())

    fun setQuery(value: String) = filters.setQuery(value)

    fun setFilter(value: TicketFilter) = filters.setFilter(value)

    fun setCommunityFilter(value: String?) = filters.setCommunity(value)

    fun setBuildingFilter(value: String?) = filters.setBuilding(value)

    fun setSort(value: TicketSort) = filters.setSort(value)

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

    /** 早于 4 个月的工单归入「更早工单」 */
    private fun archiveCutoff(): Long {
        val calendar = Calendar.getInstance()
        calendar.add(Calendar.MONTH, -4)
        return calendar.timeInMillis
    }
}
