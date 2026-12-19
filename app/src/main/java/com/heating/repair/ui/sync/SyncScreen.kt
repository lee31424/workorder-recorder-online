package com.heating.repair.ui.sync

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.heating.repair.HeatingApp
import com.heating.repair.ui.components.SectionLabel
import com.heating.repair.util.TimeFormat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as HeatingApp
    val viewModel: SyncViewModel = viewModel(
        factory = viewModelFactory {
            initializer {
                SyncViewModel(app.graph.syncEngine, app.graph.syncPrefs, app.graph.repository)
            }
        }
    )
    val state by viewModel.state.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var baseUrl by remember(state.baseUrl) { mutableStateOf(state.baseUrl) }
    var operatorName by remember { mutableStateOf(state.operatorName) }
    var editingOperator by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current

    // 操作人已更新（绑定完成）后退出编辑态，回到只读的"操作人：xxx"卡片
    LaunchedEffect(state.operatorName) {
        if (state.operatorName.isNotBlank()) editingOperator = false
    }

    LaunchedEffect(viewModel.message) {
        viewModel.message?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeMessage()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("同步设置") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = "返回")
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
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            SectionLabel("同步开关")
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("启用同步", style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = "关闭后回到纯离线，数据只存本机",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = state.enabled, onCheckedChange = viewModel::setEnabled)
            }

            SectionLabel("服务器")
            OutlinedTextField(
                value = baseUrl,
                onValueChange = {
                    baseUrl = it
                    viewModel.setBaseUrl(it)
                },
                label = { Text("NAS 地址") },
                placeholder = { Text("192.168.1.10 或 https://你的域名") },
                supportingText = { Text("局域网填 IP（自动用 18080 端口）；公网填 https://域名") },
                singleLine = true,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = KeyboardType.Uri
                ),
                modifier = Modifier.fillMaxWidth()
            )

            if (state.paired) {
                Spacer(Modifier.height(10.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text("操作人：${state.operatorName}", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "服务器 ${state.serverId} · 最后同步 ${
                                TimeFormat.short(state.lastSyncAt).ifBlank { "从未" }
                            }",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "待同步 ${viewModel.pendingCount} 条",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (state.lastError.isNotBlank()) {
                            Text(
                                text = "上次错误：${state.lastError}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                    }
                }

                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = viewModel::syncNow, enabled = !viewModel.busy) {
                        Text(if (viewModel.busy) "同步中…" else "立即同步")
                    }
                    TextButton(onClick = viewModel::unpair) { Text("解除绑定") }
                    TextButton(onClick = {
                        operatorName = state.operatorName
                        editingOperator = true
                    }) { Text("更换操作人") }
                }
            }

            if (viewModel.waitingApproval) {
                Spacer(Modifier.height(10.dp))
                SectionLabel("绑定申请")
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(Modifier.padding(14.dp)) {
                        Text("已提交申请，等待管理员批准", style = MaterialTheme.typography.bodyLarge)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = "操作人：${operatorName.ifBlank { state.operatorName }} · 设备 ${app.graph.deviceId.take(8)}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "请管理员在后台「待审批绑定申请」中点击批准；批准后这里会自动完成绑定。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        TextButton(onClick = viewModel::cancelBind) { Text("取消申请") }
                    }
                }
            }

            if (!viewModel.waitingApproval && (!state.paired || editingOperator)) {
                SectionLabel("操作人")
                OutlinedTextField(
                    value = operatorName,
                    onValueChange = { operatorName = it },
                    label = { Text("操作人姓名") },
                    placeholder = { Text("例如：操作人A") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        focusManager.clearFocus()
                    }),
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Button(
                    onClick = { viewModel.bind(baseUrl, operatorName) },
                    enabled = !viewModel.busy
                ) {
                    Text(
                        when {
                            viewModel.busy -> "绑定中…"
                            viewModel.bindTimedOut -> "继续查询审批"
                            state.paired -> "保存并重新绑定"
                            viewModel.needsResubmit -> "重新申请"
                            else -> "绑定"
                        }
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = "绑定后这台手机会记住操作人，工单历史里会显示是谁改的。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            SectionLabel("说明")
            Text(
                text = "· 同步是后台增量交换，断网也能照常建单改单\n" +
                    "· 两台设备改同一条工单的不同字段会自动合并\n" +
                    "· 删除会同步到其他设备，回收站仍保留 14 天",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(24.dp))
        }
    }
}
