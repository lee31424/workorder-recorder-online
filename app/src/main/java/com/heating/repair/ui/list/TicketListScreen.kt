package com.heating.repair.ui.list

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.ContextWrapper
import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.heating.repair.HeatingApp
import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.model.TicketStatus
import com.heating.repair.model.VisitResult
import com.heating.repair.ui.components.StatusBadge
import com.heating.repair.ui.components.CompleteResultDialog
import com.heating.repair.util.TimeFormat
import com.heating.repair.util.TextClean
import com.heating.repair.util.VisitTime
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** 主页面「再按一次退出」的确认窗口（毫秒） */
private const val EXIT_CONFIRM_WINDOW_MS = 2_000L

/** 从 Compose 的 Context 找到宿主 Activity（用于主页面二次返回后真正退出） */
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TicketListScreen(
    onOpenTicket: (String) -> Unit,
    onImport: () -> Unit,
    onSettings: () -> Unit,
    onOpenTrash: () -> Unit,
    onOpenStats: () -> Unit,
    // 仅用于 instrumented UI 测试注入基于内存数据库的 ViewModel；正常页面不传
    viewModelOverride: TicketListViewModel? = null,
    // 仅用于 UI 测试：主页面确认退出时的动作；正常页面传 null 时结束当前 Activity
    onExitConfirmed: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val app = context.applicationContext as HeatingApp
    val viewModel: TicketListViewModel = viewModelOverride ?: viewModel(
        factory = viewModelFactory {
            initializer { TicketListViewModel(app.graph.repository, app.graph.syncPrefs) }
        }
    )
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val syncState by app.graph.syncPrefs.state.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var menuExpanded by remember { mutableStateOf(false) }
    // 左滑「上膛」中的工单；点击空白处会清空它，取消这次删除
    var armedTicketId by remember { mutableStateOf<String?>(null) }
    // 处理结果弹窗对应的工单
    var resultDialogTicket by remember { mutableStateOf<TicketEntity?>(null) }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var refreshing by remember { mutableStateOf(false) }
    val onRefresh: () -> Unit = {
        if (!refreshing) {
            refreshing = true
            scope.launch {
                runCatching { app.graph.syncEngine.syncNow() }
                kotlinx.coroutines.delay(400)
                refreshing = false
            }
        }
    }

    val windowSize = LocalWindowInfo.current.containerSize

    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    var lastBackPressAt by remember { mutableLongStateOf(0L) }
    val exitApp: () -> Unit = onExitConfirmed ?: { context.findActivity()?.finish() }

    // 系统返回键 / 全面屏返回手势（与标题栏返回一致）：
    // 键盘打开时不拦截（交给 IME 先收起键盘，AppNavHost 也有一层保险）；
    // 多选状态先退出多选；左滑「上膛」先取消删除；主页面需要 2 秒内再按一次才退出，避免误触。
    BackHandler(enabled = !imeVisible) {
        when {
            selectionMode -> {
                selectionMode = false
                selectedIds = emptySet()
            }
            armedTicketId != null -> armedTicketId = null
            else -> {
                val now = SystemClock.elapsedRealtime()
                if (now - lastBackPressAt in 0..EXIT_CONFIRM_WINDOW_MS) {
                    lastBackPressAt = 0L
                    exitApp()
                } else {
                    lastBackPressAt = now
                    scope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        snackbarHostState.showSnackbar("再按一次退出")
                    }
                }
            }
        }
    }

    // 列表变化后清理已选条目
    LaunchedEffect(state.items) {
        val visible = state.items.map { it.id }.toSet()
        selectedIds = selectedIds.intersect(visible)
        if (selectedIds.isEmpty()) selectionMode = false
    }

    fun dial(phone: String) {
        if (phone.isBlank()) return
        runCatching {
            context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    if (selectionMode) {
                        Text("已选 ${selectedIds.size} 项")
                    } else {
                        Text(
                            text = "工单助手",
                            modifier = Modifier.fillMaxWidth(),
                            textAlign = TextAlign.Center
                        )
                    }
                },
                navigationIcon = {
                    if (selectionMode) {
                        IconButton(onClick = {
                            selectionMode = false
                            selectedIds = emptySet()
                        }) {
                            Icon(Icons.Default.Close, contentDescription = "退出多选")
                        }
                    }
                },
                actions = {
                    if (selectionMode) {
                        IconButton(onClick = {
                            viewModel.deleteMany(selectedIds)
                            selectionMode = false
                            selectedIds = emptySet()
                            scope.launch { snackbarHostState.showSnackbar("已移到最近删除") }
                        }) {
                            Icon(Icons.Default.Delete, contentDescription = "批量删除")
                        }
                    } else {
                        IconButton(onClick = { menuExpanded = true }) {
                            Icon(Icons.Default.MoreVert, contentDescription = "更多")
                        }
                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false }
                        ) {
                        DropdownMenuItem(
                            text = { Text("统计") },
                            onClick = {
                                menuExpanded = false
                                onOpenStats()
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("最近删除") },
                                onClick = {
                                    menuExpanded = false
                                    onOpenTrash()
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("设置") },
                                onClick = {
                                    menuExpanded = false
                                    onSettings()
                                }
                            )
                        }
                    }
                }
            )
        },
        bottomBar = {
            // 键盘打开时隐藏这条小底栏：否则它被键盘盖住却仍占 Scaffold 内容底部 padding，
            // 会在键盘上方留下一条空白
            if (!imeVisible) {
                Surface(color = MaterialTheme.colorScheme.surface) {
                    Text(
                        text = "by Lee0.0",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.End,
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(end = 14.dp, bottom = 4.dp, top = 2.dp)
                    )
                }
            }
        },
        floatingActionButton = {
            DraggableFab(
                containerWidth = windowSize.width,
                containerHeight = windowSize.height,
                onClick = onImport
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Box(
            modifier = Modifier
                .padding(padding)
                // 把 Scaffold 已给的底部 insets 标记为已消费，imePadding 才不会叠加重算
                .consumeWindowInsets(padding)
                .fillMaxSize()
                .padding(horizontal = 16.dp)
                .pointerInput(armedTicketId) {
                    if (armedTicketId != null) {
                        detectTapGestures {
                            armedTicketId = null
                        }
                    }
                }
        ) {
            PullToRefreshBox(
                isRefreshing = refreshing,
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxSize()
            ) {
                // 搜索/筛选区作为 LazyColumn 的第一个条目：随列表上滑自然折叠，下滑重新出现。
                // 标题栏、底部栏和 FAB 固定在 Scaffold 上不参与滚动；筛选条件在 ViewModel 里，
                // 折叠/展开（甚至条目被回收）都不会丢失。
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .imePadding()
                        .testTag("ticket_list"),
                    contentPadding = PaddingValues(bottom = 8.dp)
                ) {
                    item(key = "list_header") {
                        Column(Modifier.fillMaxWidth()) {
                            if (syncState.conflictCount > 0 && syncState.conflictIds.isNotEmpty()) {
                                Surface(
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                    shape = MaterialTheme.shapes.medium,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 8.dp)
                                ) {
                                    Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                        Text(
                                            text = "同步冲突：${syncState.conflictCount} 条工单已自动合并（删除优先），请核对",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onTertiaryContainer
                                        )
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                            TextButton(onClick = {
                                                syncState.conflictIds.firstOrNull()?.let(onOpenTicket)
                                            }) { Text("查看") }
                                            TextButton(onClick = viewModel::dismissConflictNotice) { Text("知道了") }
                                        }
                                    }
                                }
                            }

                            // 搜索框：强制单行（singleLine + maxLines=1），提示词不再含「描述」；
                            // 但搜索匹配仍包含报修内容 ticket.content，搜索能力不变。
                            // 高度：默认字体约 56dp（在 52~56dp 内）；大字体时允许按字体自然增高，避免文字被裁切。
                            OutlinedTextField(
                                value = state.query,
                                onValueChange = viewModel::setQuery,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 52.dp)
                                    .testTag("ticket_search_field"),
                                singleLine = true,
                                maxLines = 1,
                                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                                placeholder = {
                                    Text(
                                        text = TICKET_SEARCH_PLACEHOLDER,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            )

                            Spacer(Modifier.height(8.dp))

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                TicketFilter.ordered.forEach { filter ->
                                    FilterChip(
                                        // 搜索时跨全部工单，页签不再表示范围；点页签会退出搜索并按该页签过滤
                                        selected = state.query.isBlank() && state.filter == filter,
                                        modifier = Modifier.testTag("status_filter_${filter.name}"),
                                        onClick = {
                                            if (state.query.isNotBlank()) viewModel.setQuery("")
                                            viewModel.setFilter(filter)
                                        },
                                        label = { Text(filter.label) }
                                    )
                                }
                            }

                            Spacer(Modifier.height(8.dp))

                            // 全部小区 + 全部楼栋 + 排序：三个筛选入口同一行、等宽，不挤压不换行
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                CommunityFilter(
                                    communities = state.communities,
                                    selected = state.community,
                                    onSelect = viewModel::setCommunityFilter,
                                    modifier = Modifier.weight(1f)
                                )
                                BuildingFilter(
                                    buildings = state.buildings,
                                    selected = state.building,
                                    enabled = state.community != null,
                                    onSelect = viewModel::setBuildingFilter,
                                    modifier = Modifier.weight(1f)
                                )
                                SortFilter(
                                    sort = state.sort,
                                    expanded = sortMenuExpanded,
                                    onExpandedChange = { sortMenuExpanded = it },
                                    onSelect = { option ->
                                        viewModel.setSort(option)
                                        sortMenuExpanded = false
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            Spacer(Modifier.height(4.dp))

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (state.query.isNotBlank()) {
                                        "找到 ${state.items.size} 条（搜索范围：全部工单，含更早工单）"
                                    } else {
                                        "共 ${state.activeTotal} 条 · 未完成 ${state.undoneCount} 条 · 更早 ${state.archiveCount} 条"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("ticket_count")
                                )
                                if (selectionMode) {
                                    TextButton(onClick = {
                                        selectedIds = state.items.map { it.id }.toSet()
                                    }) { Text("全选") }
                                }
                            }

                            Spacer(Modifier.height(4.dp))
                        }
                    }

                    if (state.loaded && state.items.isEmpty()) {
                        item(key = "empty") {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 72.dp, bottom = 24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = emptyText(state.filter),
                                    style = MaterialTheme.typography.titleMedium
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = "点右下角「＋」把微信报修消息粘贴进来",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        items(items = state.items, key = { it.id }) { ticket ->
                            val isSelected = selectedIds.contains(ticket.id)
                            TicketCard(
                                ticket = ticket,
                                selectionMode = selectionMode,
                                selected = isSelected,
                                armed = armedTicketId == ticket.id,
                                onClick = {
                                    when {
                                        armedTicketId != null -> armedTicketId = null
                                        selectionMode -> {
                                            selectedIds = if (isSelected) selectedIds - ticket.id
                                            else selectedIds + ticket.id
                                        }
                                        else -> onOpenTicket(ticket.id)
                                    }
                                },
                                onLongClick = {
                                    selectionMode = true
                                    selectedIds = selectedIds + ticket.id
                                },
                                onArm = { armedTicketId = ticket.id },
                                onCancelArm = { armedTicketId = null },
                                onDelete = {
                                    armedTicketId = null
                                    viewModel.delete(ticket.id)
                                    scope.launch {
                                        snackbarHostState.showSnackbar("已移到最近删除")
                                    }
                                },
                                onSetStatus = { status -> viewModel.setStatus(ticket.id, status) },
                                onRequestComplete = { resultDialogTicket = ticket },
                                onDial = { dial(ticket.phone) }
                            )
                        }
                    }
                }
            }
        }
    }

    val dialogTicket = resultDialogTicket
    if (dialogTicket != null) {
        CompleteResultDialog(
            ticketTitle = dialogTicket.addressText.ifBlank { "（未识别地址）" },
            initialResult = dialogTicket.resultType,
            initialNote = dialogTicket.resultNote,
            onDismiss = { resultDialogTicket = null },
            onConfirm = { result, note ->
                viewModel.completeWithResult(dialogTicket.id, result, note)
                resultDialogTicket = null
                scope.launch { snackbarHostState.showSnackbar("已标记完成：${result.label}") }
            }
        )
    }
}

private fun emptyText(filter: TicketFilter): String = when (filter) {
    TicketFilter.UNDONE -> "没有未完成的工单"
    TicketFilter.DONE -> "还没有已完成的工单"
    TicketFilter.ALL -> "还没有工单"
    TicketFilter.ARCHIVE -> "没有超过 4 个月的工单"
}

/**
 * 可自由拖动的「＋」悬浮按钮。
 * - 拖动松手后左右自动吸边
 * - 位置按容器比例记忆，重启后还原
 * - 轻点（未拖动）仍然打开导入页
 */
@Composable
private fun DraggableFab(
    containerWidth: Int,
    containerHeight: Int,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val prefs = remember {
        context.getSharedPreferences("fab_position", android.content.Context.MODE_PRIVATE)
    }
    val density = LocalDensity.current
    val fabSizePx = with(density) { 56.dp.toPx() }
    val bottomReservePx = with(density) { 88.dp.toPx() }

    var offsetX by remember { mutableFloatStateOf(0f) }
    var offsetY by remember { mutableFloatStateOf(0f) }
    var restored by remember { mutableStateOf(false) }

    val maxLeft = (containerWidth - fabSizePx).coerceAtLeast(0f)
    val maxUp = (containerHeight - fabSizePx - bottomReservePx).coerceAtLeast(0f)

    LaunchedEffect(containerWidth, containerHeight) {
        if (!restored && containerWidth > 0 && containerHeight > 0) {
            restored = true
            offsetX = (prefs.getFloat("fx", 0f) * containerWidth).coerceIn(-maxLeft, 0f)
            offsetY = (prefs.getFloat("fy", 0f) * containerHeight).coerceIn(-maxUp, 0f)
        }
    }

    Box(
        modifier = Modifier
            .offset { IntOffset(offsetX.roundToInt(), offsetY.roundToInt()) }
            .pointerInput(maxLeft, maxUp) {
                detectDragGestures(
                    onDrag = { change, delta ->
                        change.consume()
                        offsetX = (offsetX + delta.x).coerceIn(-maxLeft, 0f)
                        offsetY = (offsetY + delta.y).coerceIn(-maxUp, 0f)
                    },
                    onDragEnd = {
                        // 左右吸边
                        offsetX = if (offsetX <= -maxLeft / 2f) -maxLeft else 0f
                        prefs.edit()
                            .putFloat("fx", if (containerWidth > 0) offsetX / containerWidth else 0f)
                            .putFloat("fy", if (containerHeight > 0) offsetY / containerHeight else 0f)
                            .apply()
                    }
                )
            }
    ) {
        FloatingActionButton(onClick = onClick) {
            Icon(Icons.Default.Add, contentDescription = "导入报修")
        }
    }
}

@Composable
private fun CommunityFilter(
    communities: List<String>,
    selected: String?,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        OutlinedButton(
            onClick = { expanded = true },
            modifier = Modifier
                .fillMaxWidth()
                .testTag("community_filter"),
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
        ) {
            Text(
                text = selected ?: "全部小区",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(20.dp))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("全部小区") },
                modifier = Modifier.testTag("community_option_all"),
                onClick = {
                    onSelect(null)
                    expanded = false
                }
            )
            communities.forEach { community ->
                DropdownMenuItem(
                    text = { Text(community) },
                    modifier = Modifier.testTag("community_option_$community"),
                    onClick = {
                        onSelect(community)
                        expanded = false
                    }
                )
            }
        }
    }
}

/**
 * 第二级楼栋筛选：
 * - 只有选择了具体小区（enabled）才可点；未选小区时禁用且菜单不展开
 * - 选项来自当前小区已有工单里的楼栋（自然排序、去重），默认「全部楼栋」
 */
@Composable
private fun BuildingFilter(
    buildings: List<String>,
    selected: String?,
    enabled: Boolean,
    onSelect: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    // 切回「全部小区」或数据变化导致不可用时，收起已打开的菜单
    LaunchedEffect(enabled) {
        if (!enabled) expanded = false
    }
    Box(modifier) {
        OutlinedButton(
            onClick = { expanded = true },
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .testTag("building_filter"),
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
        ) {
            Text(
                text = selected ?: "全部楼栋",
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(20.dp))
        }
        DropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("全部楼栋") },
                modifier = Modifier.testTag("building_option_all"),
                onClick = {
                    onSelect(null)
                    expanded = false
                }
            )
            buildings.forEach { building ->
                DropdownMenuItem(
                    text = { Text(building) },
                    modifier = Modifier.testTag("building_option_$building"),
                    onClick = {
                        onSelect(building)
                        expanded = false
                    }
                )
            }
        }
    }
}

/**
 * 排序入口（与小区、楼栋同一行）：
 * - 正常宽度显示「排序：最近更新 / 排序：上门时间」；
 * - 可用宽度不足（窄屏）或大字体时自动省略「排序：」前缀，只显示当前排序方式，避免挤压换行。
 */
@Composable
private fun SortFilter(
    sort: TicketSort,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (TicketSort) -> Unit,
    modifier: Modifier = Modifier
) {
    BoxWithConstraints(modifier) {
        val compact = maxWidth < 112.dp || LocalDensity.current.fontScale > 1.15f
        Box {
            OutlinedButton(
                onClick = { onExpandedChange(true) },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("sort_filter"),
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp)
            ) {
                Text(
                    text = if (compact) sort.label else "排序：${sort.label}",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.size(20.dp))
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { onExpandedChange(false) }) {
                TicketSort.ordered.forEach { option ->
                    DropdownMenuItem(
                        text = { Text(option.label) },
                        modifier = Modifier.testTag("sort_option_${option.name}"),
                        onClick = { onSelect(option) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TicketCard(
    ticket: TicketEntity,
    selectionMode: Boolean,
    selected: Boolean,
    armed: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onArm: () -> Unit,
    onCancelArm: () -> Unit,
    onDelete: () -> Unit,
    onSetStatus: (TicketStatus) -> Unit,
    onRequestComplete: () -> Unit,
    onDial: () -> Unit
) {
    val armOffsetPx = with(androidx.compose.ui.platform.LocalDensity.current) { 96.dp.toPx() }
    var widthPx by remember { mutableIntStateOf(0) }
    var offsetX by remember { mutableFloatStateOf(0f) }

    // 上膛时保持滑开；取消或换一张卡片时回原位
    LaunchedEffect(armed) {
        offsetX = if (armed) -armOffsetPx else 0f
    }

    Box(Modifier.fillMaxWidth().onSizeChanged { widthPx = it.width }) {
        // 滑开后露出的删除背景：已上膛时，点击红色区域同样可以删除
        Box(
            modifier = Modifier
                .matchParentSize()
                .padding(vertical = 3.dp)
                .background(
                    MaterialTheme.colorScheme.errorContainer,
                    RoundedCornerShape(14.dp)
                )
                .padding(horizontal = 20.dp)
                .then(
                    if (armed) {
                        Modifier.pointerInput(onDelete) {
                            // consume 掉点击，避免外层「点空白取消」抢先处理
                            detectTapGestures { onDelete() }
                        }
                    } else {
                        Modifier
                    }
                ),
            contentAlignment = Alignment.CenterEnd
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = if (armed) "点击或再次滑动删除" else "左滑删除",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
                Spacer(Modifier.width(8.dp))
                Icon(
                    Icons.Default.Delete,
                    contentDescription = "删除",
                    tint = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }

        ElevatedCard(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 3.dp)
                .offset { IntOffset(offsetX.roundToInt(), 0) }
                .pointerInput(selectionMode, armed) {
                    detectHorizontalDragGestures(
                        onDragStart = { },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            offsetX = (offsetX + dragAmount).coerceIn(-widthPx * 0.55f, 0f)
                        },
                        onDragEnd = {
                            // 按最终位置判定（而不是本次位移），否则上膛后卡片已左移，第二次很难够阈值
                            val armThreshold = widthPx * 0.22f
                            val confirmOffset = armOffsetPx + widthPx * 0.10f
                            when {
                                // 已经上膛，再往左滑过确认线 → 真正删除
                                armed && offsetX <= -confirmOffset -> onDelete()
                                // 第一次滑过阈值 → 上膛并停在这个位置
                                !armed && offsetX <= -armThreshold -> onArm()
                                // 已上膛但没滑够 → 取消这次删除
                                armed -> onCancelArm()
                                else -> offsetX = 0f
                            }
                        },
                        onDragCancel = { offsetX = if (armed) -armOffsetPx else 0f }
                    )
                }
                .combinedClickable(onClick = onClick, onLongClick = onLongClick),
            shape = MaterialTheme.shapes.medium
        ) {
            Column(Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (selectionMode) {
                        Checkbox(checked = selected, onCheckedChange = { onClick() })
                    }
                    Text(
                        text = ticket.addressText.ifBlank { "（未识别地址）" },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    StatusMenu(
                        status = ticket.status,
                        onSetStatus = onSetStatus,
                        onRequestComplete = onRequestComplete
                    )
                }

                if (ticket.content.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = ticket.content,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (ticket.contactNote.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "备注：${TextClean.singleLine(ticket.contactNote)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // 上门时间：放在备注下方，字号与颜色和备注一致
                val visitLabel = VisitTime.label(ticket.visitAt)
                if (visitLabel.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "上门：$visitLabel",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.tertiary
                    )
                }

                Spacer(Modifier.height(6.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = TimeFormat.short(ticket.updatedAt),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.weight(1f))
                    if (ticket.owner.isNotBlank()) {
                        Text(
                            text = ticket.owner,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                    }
                    if (ticket.phone.isNotBlank()) {
                        // 电话号码完整展示：不设 maxLines 截断，不省略
                        Text(
                            text = ticket.phone,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            softWrap = false
                        )
                        Spacer(Modifier.width(4.dp))
                        IconButton(onClick = onDial, modifier = Modifier.size(32.dp)) {
                            Icon(
                                Icons.Default.Call,
                                contentDescription = "拨打 ${ticket.phone}",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 卡片角标：点一下直接改状态 */
@Composable
private fun StatusMenu(
    status: TicketStatus,
    onSetStatus: (TicketStatus) -> Unit,
    onRequestComplete: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        StatusBadge(
            status = status,
            modifier = Modifier.combinedClickable(
                onClick = { expanded = true },
                onLongClick = { expanded = true }
            )
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            TicketStatus.entries.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(option.label, modifier = Modifier.weight(1f))
                            if (option == status) {
                                Spacer(Modifier.width(8.dp))
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    },
                    onClick = {
                        expanded = false
                        // 选「已完成」→ 先弹处理结果弹窗（已完成的再点可修改结果）
                        if (option == TicketStatus.DONE) {
                            onRequestComplete()
                        } else {
                            onSetStatus(option)
                        }
                    }
                )
            }
        }
    }
}
