package com.heating.repair.ui.trash

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.heating.repair.HeatingApp
import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.data.repo.TicketRepository
import com.heating.repair.util.TimeFormat
import kotlinx.coroutines.launch

/** 最近删除：软删除的工单在这里恢复或永久删除；保留 14 天后自动清理 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TrashScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as HeatingApp
    val viewModel: TrashViewModel = viewModel(
        factory = viewModelFactory {
            initializer { TrashViewModel(app.graph.repository) }
        }
    )
    val deleted by viewModel.deleted.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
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

    var selectionMode by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pendingHardDelete by remember { mutableStateOf<TicketEntity?>(null) }
    var confirmBatchDelete by remember { mutableStateOf(false) }

    // 系统返回 / 全面屏返回手势：多选状态下先退出多选（与标题栏的关闭按钮一致），不直接离开页面
    BackHandler(enabled = selectionMode) {
        selectionMode = false
        selectedIds = emptySet()
    }

    // 列表变化后清理已选条目
    LaunchedEffect(deleted) {
        val visible = deleted.map { it.id }.toSet()
        selectedIds = selectedIds.intersect(visible)
        if (selectedIds.isEmpty()) selectionMode = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    if (selectionMode) Text("已选 ${selectedIds.size} 项") else Text("最近删除")
                },
                navigationIcon = {
                    IconButton(onClick = {
                        if (selectionMode) {
                            selectionMode = false
                            selectedIds = emptySet()
                        } else {
                            onBack()
                        }
                    }) {
                        Icon(
                            if (selectionMode) Icons.Default.Close else Icons.Default.ArrowBack,
                            contentDescription = if (selectionMode) "退出多选" else "返回"
                        )
                    }
                },
                actions = {
                    if (selectionMode) {
                        TextButton(onClick = {
                            selectedIds = deleted.map { it.id }.toSet()
                        }) { Text("全选") }
                        IconButton(onClick = { confirmBatchDelete = true }) {
                            Icon(Icons.Default.Delete, contentDescription = "批量永久删除")
                        }
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .padding(horizontal = 16.dp)
        ) {
            Text(
                text = "删除的工单保留 ${TicketRepository.TRASH_RETENTION_DAYS} 天，到期自动永久删除；也可手动恢复。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp)
            )

            if (deleted.isEmpty()) {
                Text(
                    text = "没有已删除的工单",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(top = 24.dp)
                )
            } else {
                PullToRefreshBox(
                    isRefreshing = refreshing,
                    onRefresh = onRefresh,
                    modifier = Modifier.weight(1f)
                ) {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                    items(items = deleted, key = { it.id }) { ticket ->
                        val selected = selectedIds.contains(ticket.id)
                        Card(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 5.dp)
                                .combinedClickable(
                                    onClick = {
                                        if (selectionMode) {
                                            selectedIds = if (selected) selectedIds - ticket.id
                                            else selectedIds + ticket.id
                                        }
                                    },
                                    onLongClick = {
                                        selectionMode = true
                                        selectedIds = selectedIds + ticket.id
                                    }
                                ),
                            shape = MaterialTheme.shapes.medium
                        ) {
                            Column(Modifier.padding(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (selectionMode) {
                                        Checkbox(checked = selected, onCheckedChange = {
                                            selectedIds = if (selected) selectedIds - ticket.id
                                            else selectedIds + ticket.id
                                        })
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            text = ticket.addressText.ifBlank { "（未识别地址）" },
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        if (ticket.content.isNotBlank()) {
                                            Text(
                                                text = ticket.content,
                                                style = MaterialTheme.typography.bodySmall,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }

                                Spacer(Modifier.height(6.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "删除于 ${TimeFormat.short(ticket.deletedAt)} · 还剩 ${daysLeft(ticket.deletedAt)} 天",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        textAlign = TextAlign.Start,
                                        modifier = Modifier.weight(1f)
                                    )
                                    if (!selectionMode) {
                                        TextButton(onClick = {
                                            viewModel.restore(ticket.id)
                                            scope.launch { snackbarHostState.showSnackbar("已恢复") }
                                        }) {
                                            Text("恢复")
                                        }
                                        IconButton(onClick = { pendingHardDelete = ticket }) {
                                            Icon(
                                                Icons.Default.Delete,
                                                contentDescription = "永久删除",
                                                tint = MaterialTheme.colorScheme.error
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    }
                }
            }
        }
    }

    val target = pendingHardDelete
    if (target != null) {
        AlertDialog(
            onDismissRequest = { pendingHardDelete = null },
            title = { Text("永久删除这条工单？") },
            text = { Text("删除后无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.deleteForever(target.id)
                    pendingHardDelete = null
                    scope.launch { snackbarHostState.showSnackbar("已永久删除") }
                }) {
                    Text("永久删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingHardDelete = null }) { Text("取消") }
            }
        )
    }

    if (confirmBatchDelete) {
        AlertDialog(
            onDismissRequest = { confirmBatchDelete = false },
            title = { Text("永久删除选中的 ${selectedIds.size} 条工单？") },
            text = { Text("删除后无法恢复。") },
            confirmButton = {
                TextButton(onClick = {
                    val ids = selectedIds
                    confirmBatchDelete = false
                    selectionMode = false
                    selectedIds = emptySet()
                    viewModel.deleteForeverMany(ids)
                    scope.launch { snackbarHostState.showSnackbar("已永久删除 ${ids.size} 条") }
                }) {
                    Text("永久删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmBatchDelete = false }) { Text("取消") }
            }
        )
    }
}

/** 距自动清理还剩几天（向上取整，最少 0） */
private fun daysLeft(deletedAt: Long?): Int {
    if (deletedAt == null) return 0
    val expiry = deletedAt + TicketRepository.TRASH_RETENTION_DAYS * 24L * 60 * 60 * 1000
    val remaining = expiry - System.currentTimeMillis()
    if (remaining <= 0L) return 0
    return ((remaining + 86_399_999L) / 86_400_000L).toInt()
}
