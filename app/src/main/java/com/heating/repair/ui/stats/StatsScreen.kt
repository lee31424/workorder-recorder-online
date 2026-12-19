package com.heating.repair.ui.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.heating.repair.HeatingApp
import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.ui.components.StatusBadge
import com.heating.repair.util.TimeFormat
import com.heating.repair.util.VisitTime
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsScreen(
    onBack: () -> Unit,
    onOpenTicket: (String) -> Unit
) {
    val context = LocalContext.current
    val app = context.applicationContext as HeatingApp
    val viewModel: StatsViewModel = viewModel(
        factory = viewModelFactory {
            initializer { StatsViewModel(app.graph.repository) }
        }
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    var showCommunityPicker by remember { mutableStateOf(false) }
    var showBuildingPicker by remember { mutableStateOf(false) }
    var showFromPicker by remember { mutableStateOf(false) }
    var showToPicker by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("统计") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (state.hasFilter) {
                        TextButton(onClick = { viewModel.resetAllFilters() }) {
                            Text("清空筛选")
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(horizontal = 16.dp)
        ) {
            // ---- 分组维度 ----
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatsDimension.entries.forEach { dim ->
                    FilterChip(
                        selected = state.dimension == dim,
                        onClick = { viewModel.setDimension(dim) },
                        label = { Text(dim.label) }
                    )
                }
            }

            Spacer(Modifier.height(6.dp))

            // ---- 多条件并行筛选 ----
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(onClick = { showCommunityPicker = true }) {
                    Text(
                        if (state.selectedCommunities.isEmpty()) "小区"
                        else "小区(${state.selectedCommunities.size})",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                OutlinedButton(onClick = { showBuildingPicker = true }) {
                    Text(
                        if (state.selectedBuildings.isEmpty()) "楼栋"
                        else "楼栋(${state.selectedBuildings.size})",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                OutlinedButton(onClick = { showFromPicker = true }) {
                    Text(dateText(state.dateFrom) ?: "开始日期", style = MaterialTheme.typography.labelMedium)
                }
                OutlinedButton(onClick = { showToPicker = true }) {
                    Text(dateText(state.dateTo) ?: "结束日期", style = MaterialTheme.typography.labelMedium)
                }
            }

            Spacer(Modifier.height(6.dp))

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StatusFilter.entries.forEach { filter ->
                    FilterChip(
                        selected = state.statusFilter == filter,
                        onClick = { viewModel.setStatusFilter(filter) },
                        label = { Text(filter.label) }
                    )
                }
            }

            Spacer(Modifier.height(6.dp))

            // 日期依据（影响日期区间筛选与「按日期」分组）
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "日期依据",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                DateBasis.entries.forEach { basis ->
                    FilterChip(
                        selected = state.dateBasis == basis,
                        onClick = { viewModel.setDateBasis(basis) },
                        label = { Text(basis.label, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            Text(
                text = "共 ${state.totalCount} 条 · 未完成 ${state.undoneCount} 条 · 已完成 ${state.doneCount} 条 · ${state.groups.size} 组",
                style = MaterialTheme.typography.titleSmall
            )

            Spacer(Modifier.height(6.dp))

            if (state.groups.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Text(
                        text = if (state.hasFilter) "没有符合筛选条件的工单" else "暂无可统计的数据",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(modifier = Modifier.weight(1f)) {
                    state.groups.forEach { group ->
                        // 分组标题
                        item(key = "h-${group.label}") {
                            GroupHeader(group)
                        }
                        // 组内具体工单
                        items(group.tickets, key = { "t-${it.id}" }) { ticket ->
                            StatTicketRow(ticket = ticket, onClick = { onOpenTicket(ticket.id) })
                        }
                    }
                    item(key = "tail") { Spacer(Modifier.height(16.dp)) }
                }
            }
        }
    }

    if (showCommunityPicker) {
        MultiSelectDialog(
            title = "选择小区",
            options = state.communityOptions,
            selected = state.selectedCommunities,
            onToggle = viewModel::toggleCommunity,
            onClear = { viewModel.clearCommunities() },
            onDismiss = { showCommunityPicker = false }
        )
    }

    if (showBuildingPicker) {
        MultiSelectDialog(
            title = "选择楼栋",
            options = state.buildingOptions,
            selected = state.selectedBuildings,
            onToggle = viewModel::toggleBuilding,
            onClear = { viewModel.clearBuildings() },
            onDismiss = { showBuildingPicker = false }
        )
    }

    if (showFromPicker) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = state.dateFrom?.let(::localDateToUtcMillis)
        )
        DatePickerDialog(
            onDismissRequest = { showFromPicker = false },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.setDateFrom(pickerState.selectedDateMillis)
                    showFromPicker = false
                }) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { showFromPicker = false }) { Text("取消") }
            }
        ) {
            DatePicker(state = pickerState)
        }
    }

    if (showToPicker) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = state.dateTo?.let(::localDateToUtcMillis)
        )
        DatePickerDialog(
            onDismissRequest = { showToPicker = false },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.setDateTo(pickerState.selectedDateMillis)
                    showToPicker = false
                }) { Text("确定") }
            },
            dismissButton = {
                TextButton(onClick = { showToPicker = false }) { Text("取消") }
            }
        ) {
            DatePicker(state = pickerState)
        }
    }
}

@Composable
private fun GroupHeader(group: StatGroup) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 4.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = group.label,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "${group.total} 条",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }
        Text(
            text = "未完成 ${group.undone} · 已完成 ${group.done}",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun StatTicketRow(ticket: TicketEntity, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = ticket.addressText.ifBlank { "（未识别地址）" },
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            StatusBadge(ticket.status)
        }

        if (ticket.content.isNotBlank()) {
            Text(
                text = ticket.content,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        val meta = buildList {
            if (ticket.owner.isNotBlank()) add(ticket.owner)
            if (ticket.phone.isNotBlank()) add(ticket.phone)
            val visit = VisitTime.label(ticket.visitAt)
            if (visit.isNotBlank()) add("上门 $visit")
            if (ticket.resultText.isNotBlank()) add("结果：${ticket.resultText}")
            add(TimeFormat.short(ticket.createdAt))
        }
        Text(
            text = meta.joinToString(" · "),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun MultiSelectDialog(
    title: String,
    options: List<String>,
    selected: Set<String>,
    onToggle: (String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            if (options.isEmpty()) {
                Text(
                    text = "暂无可选项",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Column(
                    modifier = Modifier
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    options.forEach { option ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onToggle(option) }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = selected.contains(option), onCheckedChange = { onToggle(option) })
                            Text(option, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("完成") }
        },
        dismissButton = {
            TextButton(onClick = {
                onClear()
                onDismiss()
            }) { Text("清空") }
        }
    )
}

private fun dateText(timestamp: Long?): String? =
    timestamp?.let { SimpleDateFormat("MM-dd", Locale.CHINA).format(Date(it)) }

/**
 * DatePicker 用 UTC 0 点表示「哪一天」；本地 startOfDay 直接传过去会显示成前一天。
 * 这里把本地日期的年月日转成 UTC 0 点毫秒。
 */
private fun localDateToUtcMillis(localMillis: Long): Long {
    val local = Calendar.getInstance().apply { timeInMillis = localMillis }
    return Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
        clear()
        set(local.get(Calendar.YEAR), local.get(Calendar.MONTH), local.get(Calendar.DAY_OF_MONTH), 0, 0, 0)
    }.timeInMillis
}
