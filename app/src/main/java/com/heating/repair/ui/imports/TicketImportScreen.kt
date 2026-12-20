package com.heating.repair.ui.imports

import android.content.ClipboardManager
import android.content.Context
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
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedIconButton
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.heating.repair.HeatingApp
import com.heating.repair.R
import com.heating.repair.ui.components.ConfidenceBadge
import com.heating.repair.ui.components.StatusBadge
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TicketImportScreen(
    initialText: String,
    fromShare: Boolean,
    onBack: () -> Unit,
    onSaved: () -> Unit,
    // 仅用于 instrumented UI 测试注入 ViewModel；正常页面不传
    viewModelOverride: ImportViewModel? = null
) {
    val context = LocalContext.current
    val app = context.applicationContext as HeatingApp
    val viewModel: ImportViewModel = viewModelOverride ?: viewModel(
        factory = viewModelFactory {
            initializer {
                ImportViewModel(app.graph.repository, app.graph.settings, fromShare)
            }
        }
    )
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        viewModel.prefillIfNeeded(initialText)
    }

    LaunchedEffect(viewModel.message) {
        val message = viewModel.message
        if (!message.isNullOrBlank()) {
            snackbarHostState.showSnackbar(message)
            viewModel.consumeMessage()
        }
    }

    val selectedCount = viewModel.drafts.count { it.selected }

    var showDiscardDialog by remember { mutableStateOf(false) }
    val keyboardController = LocalSoftwareKeyboardController.current
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    // 已粘贴文本或已解析出草稿，都算尚未保存的内容；保存中不允许返回
    val hasUnsavedChanges = viewModel.inputText.isNotBlank() || viewModel.drafts.isNotEmpty()

    // 标题栏返回箭头与系统返回 / 全面屏返回手势走同一入口：
    // 键盘打开时先收起键盘；有未保存内容时确认是否放弃；保存中忽略返回；否则直接返回。
    fun requestBack() {
        when {
            viewModel.saving -> return
            imeVisible -> keyboardController?.hide()
            hasUnsavedChanges -> showDiscardDialog = true
            else -> onBack()
        }
    }
    BackHandler(enabled = !imeVisible) { requestBack() }

    // 解析按钮旁的保存图标按钮与底部「保存 N 条工单」按钮共用同一保存逻辑
    val saveSelected: () -> Unit = {
        viewModel.save {
            scope.launch { snackbarHostState.showSnackbar("已保存") }
            onSaved()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (fromShare) "从微信分享导入" else "粘贴报修") },
                navigationIcon = {
                    IconButton(onClick = { requestBack() }) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            // 键盘弹出时隐藏底部保存栏：否则 Scaffold 仍为它预留高度，而它实际被键盘盖住，
            // 会在键盘上方出现一条空白带（解析按钮旁的保存图标仍可用）
            if (!imeVisible && viewModel.drafts.isNotEmpty()) {
                Surface(tonalElevation = 3.dp) {
                    Button(
                        onClick = saveSelected,
                        enabled = selectedCount > 0 && !viewModel.saving,
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(16.dp)
                    ) {
                        Text(if (viewModel.saving) "保存中…" else "保存 $selectedCount 条工单")
                    }
                }
            }
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                // 把 Scaffold 已给的底部 insets 标记为已消费，imePadding 才不会和它叠加重算，
                // 键盘上方不会多出一条空白
                .consumeWindowInsets(padding)
                .fillMaxSize()
                .imePadding()
                .padding(horizontal = 16.dp)
        ) {
            OutlinedTextField(
                value = viewModel.inputText,
                onValueChange = viewModel::setInput,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .testTag("import_text_input"),
                placeholder = { Text("把微信里的报修消息粘贴到这里（可一次多条，用空行分隔）") },
                label = { Text("报修文本") }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                    if (!text.isNullOrBlank()) {
                        viewModel.setInput(text)
                        viewModel.parse()
                    } else {
                        scope.launch { snackbarHostState.showSnackbar("剪贴板是空的") }
                    }
                }) {
                    Text("从剪贴板粘贴")
                }
                Button(
                    onClick = { viewModel.parse() },
                    enabled = viewModel.inputText.isNotBlank() && !viewModel.parsing,
                    modifier = Modifier.testTag("import_parse_button")
                ) {
                    Text(if (viewModel.parsing) "解析中…" else "解析")
                }
                // 解析后可直接保存（与底部保存按钮同一逻辑）；未解析出已勾选工单或保存中时禁用
                OutlinedIconButton(
                    onClick = saveSelected,
                    enabled = selectedCount > 0 && !viewModel.saving,
                    modifier = Modifier.testTag("import_save_button")
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_save),
                        contentDescription = "保存工单"
                    )
                }
            }

            if (viewModel.parseWarnings.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(
                    text = viewModel.parseWarnings.joinToString("；"),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(8.dp))

            if (viewModel.drafts.isEmpty()) {
                Text(
                    text = "粘贴文本后点「解析」，会在这里逐条列出识别结果，\n每一条都可以改，确认后再保存。",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text(
                    text = "解析出 ${viewModel.drafts.size} 条，勾选要保存的条目并核对字段",
                    style = MaterialTheme.typography.labelLarge
                )
                LazyColumn(modifier = Modifier.weight(1f)) {
                    itemsIndexed(viewModel.drafts) { index, draft ->
                        DraftCard(
                            draft = draft,
                            defaultStatus = viewModel.defaultStatus,
                            onToggle = { viewModel.toggleSelected(index) },
                            onRemove = { viewModel.removeDraft(index) },
                            onChange = { transform ->
                                viewModel.updateDraft(index, transform)
                            }
                        )
                    }
                }
            }
        }
    }

    // 重复工单提醒弹窗
    if (viewModel.pendingDuplicates.isNotEmpty()) {
        val hits = viewModel.pendingDuplicates
        AlertDialog(
            onDismissRequest = { viewModel.dismissDuplicates() },
            title = { Text(if (hits.size == 1) "重复工单提醒" else "有 ${hits.size} 条重复工单") },
            text = {
                Column {
                    LazyColumn(modifier = Modifier.height(220.dp)) {
                        itemsIndexed(hits) { _, hit ->
                            Column(Modifier.padding(vertical = 6.dp)) {
                                Text(
                                    text = hit.draftTitle,
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    text = hit.message,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { viewModel.confirmContinueSave() }) {
                    Text("继续创建")
                }
            },
            dismissButton = {
                TextButton(onClick = { viewModel.dismissDuplicates() }) { Text("取消") }
            }
        )
    }

    if (showDiscardDialog) {
        AlertDialog(
            onDismissRequest = { showDiscardDialog = false },
            title = { Text("放弃未保存的修改？") },
            text = { Text("你粘贴或修改的内容还没有保存，返回后这些内容会丢失。") },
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
}

@Composable
private fun DraftCard(
    draft: DraftTicket,
    defaultStatus: com.heating.repair.model.TicketStatus,
    onToggle: () -> Unit,
    onRemove: () -> Unit,
    onChange: ((DraftTicket) -> DraftTicket) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        shape = MaterialTheme.shapes.medium
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = draft.selected, onCheckedChange = { onToggle() })
                Text(
                    text = draft.addressText.ifBlank { "（未识别地址，请补充）" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                ConfidenceBadge(draft.confidence)
                IconButton(onClick = onRemove, modifier = Modifier.size(32.dp)) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = "移除这一条",
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            if (draft.duplicate) {
                Text(
                    text = "⚠ 疑似重复：库里已有相同手机号/地址/描述",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CompactField(
                    label = "小区",
                    value = draft.community,
                    modifier = Modifier.weight(1.4f),
                    onChange = { value -> onChange { it.copy(community = value) } }
                )
                CompactField(
                    label = "楼栋",
                    value = draft.building,
                    modifier = Modifier.weight(1f),
                    onChange = { value -> onChange { it.copy(building = value) } }
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CompactField(
                    label = "单元",
                    value = draft.unit,
                    modifier = Modifier.weight(1f),
                    onChange = { value -> onChange { it.copy(unit = value) } }
                )
                CompactField(
                    label = "房号",
                    value = draft.room,
                    modifier = Modifier.weight(1f),
                    onChange = { value -> onChange { it.copy(room = value) } }
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CompactField(
                    label = "业主",
                    value = draft.owner,
                    modifier = Modifier.weight(1f),
                    onChange = { value -> onChange { it.copy(owner = value) } }
                )
                CompactField(
                    label = "电话",
                    value = draft.phone,
                    modifier = Modifier.weight(1.4f),
                    keyboardType = KeyboardType.Phone,
                    onChange = { value -> onChange { it.copy(phone = value) } }
                )
            }
            CompactField(
                label = "故障描述",
                value = draft.content,
                modifier = Modifier.fillMaxWidth(),
                singleLine = false,
                onChange = { value -> onChange { it.copy(content = value) } }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "默认状态 ${defaultStatus.label}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.weight(1f))
                StatusBadge(status = defaultStatus)
            }

            if (draft.warnings.isNotEmpty()) {
                Text(
                    text = draft.warnings.joinToString("；"),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            RawTextToggle(draft.rawText)
        }
    }
}

@Composable
private fun RawTextToggle(rawText: String) {
    var expanded by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    if (rawText.isBlank()) return
    Column {
        TextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "收起原文" else "查看原文")
        }
        if (expanded) {
            Text(
                text = rawText,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun CompactField(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    singleLine: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    onChange: (String) -> Unit
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = modifier,
        label = { Text(label, style = MaterialTheme.typography.labelSmall) },
        singleLine = singleLine,
        textStyle = MaterialTheme.typography.bodyMedium,
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = keyboardType)
    )
}
