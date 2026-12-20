package com.heating.repair.ui.detail

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.heating.repair.HeatingApp
import com.heating.repair.data.entity.HistoryEntity
import com.heating.repair.data.entity.TicketEntity
import com.heating.repair.model.HistoryAction
import com.heating.repair.model.TicketStatus
import com.heating.repair.ui.components.CompleteResultDialog
import com.heating.repair.ui.components.VisitTimeDialog
import com.heating.repair.util.VisitTime
import com.heating.repair.ui.components.SectionLabel
import com.heating.repair.ui.components.StatusBadge
import com.heating.repair.util.TimeFormat
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TicketDetailScreen(
    ticketId: String,
    onBack: () -> Unit,
    // 仅用于 instrumented UI 测试注入基于内存数据库的 ViewModel；正常页面不传
    viewModelOverride: TicketDetailViewModel? = null
) {
    val context = LocalContext.current
    val app = context.applicationContext as HeatingApp
    val viewModel: TicketDetailViewModel = viewModelOverride ?: viewModel(
        factory = viewModelFactory {
            initializer {
                TicketDetailViewModel(app.graph.repository, ticketId, app.graph.syncEngine)
            }
        }
    )
    val ticket by viewModel.ticket.collectAsStateWithLifecycle()
    val history by viewModel.history.collectAsStateWithLifecycle()

    // 旋转屏幕/进程重建后恢复编辑草稿（自定义 Saver，只用 Bundle 保存）
    var edited by rememberSaveable(stateSaver = TicketEditSaver) {
        mutableStateOf<TicketEntity?>(ticket)
    }
    var baseRev by rememberSaveable { androidx.compose.runtime.mutableIntStateOf(0) }
    var showDiscardDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showResultDialog by remember { mutableStateOf(false) }
    var showVisitDialog by remember { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(ticket?.id) {
        val current = ticket
        if (current != null && edited == null) {
            edited = current
            baseRev = current.rev
        }
    }

    val dirty = edited != null && ticket != null && edited!!.editableChanged(ticket!!)
    val remoteChanged = ticket != null && edited != null && ticket!!.rev != baseRev && dirty

    val keyboardController = LocalSoftwareKeyboardController.current
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    // 标题栏返回箭头与系统返回 / 全面屏返回手势走同一入口：
    // 键盘打开时先收起键盘；有未保存草稿时先确认是否放弃；否则返回上一页。
    fun requestBack() {
        when {
            imeVisible -> keyboardController?.hide()
            dirty -> showDiscardDialog = true
            else -> onBack()
        }
    }
    // 键盘可见时不注册（让 IME 先收起键盘）；其余情况统一走 requestBack
    BackHandler(enabled = !imeVisible) { requestBack() }

    // 打开详情先向服务端确认；停留在详情页期间也定期复核
    LaunchedEffect(ticketId) {
        while (true) {
            viewModel.verifyOnServer()
            kotlinx.coroutines.delay(15_000)
        }
    }

    val deletedOnServer by viewModel.deletedOnServer.collectAsStateWithLifecycle()
    if (deletedOnServer) {
        AlertDialog(
            onDismissRequest = {
                viewModel.dismissDeleted()
                onBack()
            },
            title = { Text("工单已被删除") },
            text = { Text("这张工单在服务端已被删除，本机将同步移入「最近删除」（删除时间与操作人以服务端记录为准）。") },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.dismissDeleted()
                    onBack()
                }) { Text("知道了") }
            }
        )
    }

    fun dial(phone: String) {
        if (phone.isBlank()) return
        runCatching {
            context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
            viewModel.logCall()
        }
    }

    val current = edited
    val liveStatus = ticket?.status ?: current?.status ?: TicketStatus.UNDONE

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("工单详情") },
                navigationIcon = {
                    IconButton(onClick = { requestBack() }) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    IconButton(onClick = { showDeleteDialog = true }) {
                        Icon(Icons.Default.Delete, contentDescription = "删除工单")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        if (current == null) {
            Column(
                modifier = Modifier
                    .padding(padding)
                    .fillMaxSize()
                    .padding(24.dp)
            ) {
                Text("工单不存在或已删除")
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            if (remoteChanged) {
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                ) {
                    Text(
                        text = "这条工单已被其他设备更新。保存时只提交你改过的字段，其余字段保留最新值。",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = current.addressText.ifBlank { "（未填地址）" },
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                StatusBadge(liveStatus)
            }

            Text(
                text = "创建 ${TimeFormat.full(current.createdAt)} · 更新 ${TimeFormat.full(ticket?.updatedAt ?: current.updatedAt)}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            SectionLabel("状态")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TicketStatus.entries.forEach { status ->
                    if (status == liveStatus) {
                        Button(modifier = Modifier.weight(1f), onClick = {
                            if (status == TicketStatus.DONE) showResultDialog = true
                        }) { Text(status.label) }
                    } else {
                        OutlinedButton(modifier = Modifier.weight(1f), onClick = {
                            if (status == TicketStatus.DONE) {
                                showResultDialog = true
                            } else {
                                viewModel.setStatus(status)
                            }
                        }) { Text(status.label) }
                    }
                }
            }

            // 已完成时显示处理结果，可再次修改
            if (liveStatus.isDone) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "处理结果：${ticket?.resultText?.ifBlank { "（未填写）" } ?: "（未填写）"}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = { showResultDialog = true }) { Text("修改") }
                }
            }

            SectionLabel("上门时间")
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = VisitTime.label(ticket?.visitAt ?: current.visitAt)
                        .ifBlank { "未设置" },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (VisitTime.isExpired(ticket?.visitAt ?: current.visitAt)) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(onClick = { showVisitDialog = true }) {
                    Text(if ((ticket?.visitAt ?: current.visitAt) == null) "设置" else "修改")
                }
            }

            SectionLabel("联系业主")
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = current.phone,
                    onValueChange = { edited = current.copy(phone = it) },
                    label = { Text("电话") },
                    singleLine = true,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = KeyboardType.Phone
                    ),
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(onClick = { dial(current.phone) }) {
                    Icon(Icons.Default.Call, contentDescription = null, modifier = Modifier.height(18.dp))
                    Spacer(Modifier.height(0.dp))
                    Text("拨号", modifier = Modifier.padding(start = 6.dp))
                }
            }

            SectionLabel("地址与业主")
            OutlinedTextField(
                value = current.community,
                onValueChange = { edited = current.copy(community = it) },
                label = { Text("小区") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("detail_community_field")
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = current.building,
                    onValueChange = { edited = current.copy(building = it) },
                    label = { Text("楼栋") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = current.unit,
                    onValueChange = { edited = current.copy(unit = it) },
                    label = { Text("单元") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = current.room,
                    onValueChange = { edited = current.copy(room = it) },
                    label = { Text("房号") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = current.owner,
                    onValueChange = { edited = current.copy(owner = it) },
                    label = { Text("业主") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = current.assignee,
                    onValueChange = { edited = current.copy(assignee = it) },
                    label = { Text("维修人") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
            }

            SectionLabel("报修内容")
            OutlinedTextField(
                value = current.content,
                onValueChange = { edited = current.copy(content = it) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp),
                label = { Text("故障描述") }
            )

            SectionLabel("联系备注")
            OutlinedTextField(
                value = current.contactNote,
                onValueChange = { edited = current.copy(contactNote = it) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(90.dp),
                placeholder = { Text("例如：业主白天不在家，晚上 7 点后联系") }
            )

            Spacer(Modifier.height(12.dp))

            Button(
                onClick = {
                    // 状态是即时生效的，保存字段时用库里的最新值，避免把状态改回去
                    val toSave = current.copy(
                        status = liveStatus,
                        completedAt = ticket?.completedAt
                    )
                    viewModel.save(toSave) {
                        // 保存后直接回主界面
                        onBack()
                    }
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("保存修改")
            }

            SectionLabel("操作历史")
            if (history.isEmpty()) {
                Text(
                    text = "暂无记录",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                history.forEach { item ->
                    HistoryRow(item)
                }
            }

            if (current.rawText.isNotBlank()) {
                SectionLabel("原始报修文本")
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = current.rawText,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(12.dp)
                    )
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    if (showDeleteDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("删除这条工单？") },
            text = { Text("删除后可在「最近删除」恢复，操作历史会保留。") },
            confirmButton = {
                TextButton(onClick = {
                    showDeleteDialog = false
                    viewModel.delete { onBack() }
                }) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteDialog = false }) { Text("取消") }
            }
        )
    }
    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("放弃未保存的修改？") },
            text = { Text("你修改的内容还没有保存，返回后这些修改会丢失。") },
            confirmButton = {
                TextButton(onClick = {
                    showDiscardDialog = false
                    onBack()
                }) { Text("放弃") }
            },
            dismissButton = {
                TextButton(onClick = { showDiscardDialog = false }) { Text("继续编辑") }
            }
        )
    }
    if (showResultDialog) {
        val target = ticket ?: current
        if (target != null) {
            CompleteResultDialog(
                ticketTitle = target.addressText.ifBlank { "（未识别地址）" },
                initialResult = target.resultType,
                initialNote = target.resultNote,
                onDismiss = { showResultDialog = false },
                onConfirm = { result, note ->
                    viewModel.completeWithResult(result, note)
                    showResultDialog = false
                    scope.launch { snackbarHostState.showSnackbar("已标记完成：${result.label}") }
                }
            )
        }
    }

    if (showVisitDialog) {
        VisitTimeDialog(
            initial = ticket?.visitAt ?: current?.visitAt,
            onDismiss = { showVisitDialog = false },
            onConfirm = { picked ->
                viewModel.setVisitAt(picked)
                showVisitDialog = false
                scope.launch {
                    snackbarHostState.showSnackbar(
                        if (picked == null) "已清除上门时间" else "上门时间：${VisitTime.label(picked)}"
                    )
                }
            }
        )
    }}


@Composable
private fun HistoryRow(item: HistoryEntity) {
    Column(Modifier.padding(vertical = 5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // 操作历史主要看「谁改的」
            Text(
                text = item.operator.ifBlank { "未知操作人" },
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = HistoryAction.fromName(item.action).label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = TimeFormat.short(item.createdAt),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = item.detail,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        HorizontalDivider(Modifier.padding(top = 6.dp))
    }
}

/** 详情页「可编辑字段」是否有改动（状态/上门时间/处理结果等是即时生效的，不算草稿） */
private fun TicketEntity.editableChanged(other: TicketEntity): Boolean =
    community != other.community || building != other.building || unit != other.unit ||
        room != other.room || owner != other.owner || phone != other.phone ||
        phone2 != other.phone2 || content != other.content ||
        contactNote != other.contactNote || assignee != other.assignee
