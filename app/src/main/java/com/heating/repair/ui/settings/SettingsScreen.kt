package com.heating.repair.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.heating.repair.BuildConfig
import com.heating.repair.HeatingApp
import com.heating.repair.data.db.AppDatabase
import com.heating.repair.model.ThemeMode
import com.heating.repair.model.TicketStatus
import com.heating.repair.ui.components.SectionLabel
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit,
    onOpenCommunities: () -> Unit,
    onOpenSync: () -> Unit = {}
) {
    val context = LocalContext.current
    val app = context.applicationContext as HeatingApp
    val viewModel: SettingsViewModel = viewModel(
        factory = viewModelFactory {
            initializer { SettingsViewModel(app.graph.repository, app.graph.settings) }
        }
    )
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val activeCount by viewModel.activeCount.collectAsStateWithLifecycle()
    val themeMode by app.graph.theme.mode.collectAsStateWithLifecycle()
    val syncState by app.graph.syncPrefs.state.collectAsStateWithLifecycle()
    val updateState by app.graph.updateManager.state.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    val csvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val count = viewModel.exportCsv(context, uri)
            snackbarHostState.showSnackbar(
                if (count >= 0) "已导出 $count 条工单" else "导出失败"
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("设置") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
        ) {
            SectionLabel("多设备同步")
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenSync)
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("同步设置", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = if (syncState.paired) "操作人：${syncState.operatorName}" else "未绑定（当前为纯离线）",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
                }
            }

            SectionLabel("小区名单")
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onOpenCommunities)
            ) {
                Row(
                    modifier = Modifier.padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("管理小区名单", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            text = "当前 ${settings.communities.size} 个",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null)
                }
            }

            SectionLabel("默认状态")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TicketStatus.entries.forEach { status ->
                    FilterChip(
                        selected = settings.defaultStatus == status,
                        onClick = { viewModel.setDefaultStatus(status) },
                        label = { Text(status.label) }
                    )
                }
            }

            SectionLabel("主题")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ThemeMode.entries.forEach { mode ->
                    FilterChip(
                        selected = themeMode == mode,
                        onClick = { app.graph.theme.setMode(mode) },
                        label = { Text(mode.label) }
                    )
                }
            }

            SectionLabel("数据")
            OutlinedButton(onClick = {
                val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.CHINA).format(Date())
                csvLauncher.launch("供暖报修工单_$stamp.csv")
            }) {
                Text("导出 CSV")
            }

            SectionLabel("应用更新")
            Text(
                text = "当前版本 ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）",
                style = MaterialTheme.typography.bodyMedium
            )
            val updateStatus = when (updateState.phase) {
                com.heating.repair.data.update.UpdatePhase.CHECKING -> "正在检查更新…"
                com.heating.repair.data.update.UpdatePhase.UPTODATE -> updateState.message.ifBlank { "当前已是最新版本" }
                com.heating.repair.data.update.UpdatePhase.AVAILABLE ->
                    "发现新版本 v${updateState.update?.versionName.orEmpty()}" +
                        if (updateState.update?.mandatory == true) "（强制更新）" else ""
                com.heating.repair.data.update.UpdatePhase.DOWNLOADING -> "正在下载 ${updateState.progress}%"
                com.heating.repair.data.update.UpdatePhase.VERIFYING -> "正在校验安装包…"
                com.heating.repair.data.update.UpdatePhase.READY -> "安装包已校验，等待系统安装"
                com.heating.repair.data.update.UpdatePhase.FAILED,
                com.heating.repair.data.update.UpdatePhase.NOT_CONFIGURED -> updateState.message
                else -> "尚未检查"
            }
            if (updateState.phase != com.heating.repair.data.update.UpdatePhase.IDLE) {
                Text(
                    text = updateStatus,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (updateState.phase == com.heating.repair.data.update.UpdatePhase.FAILED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { app.graph.updateManager.checkForUpdate(manual = true) },
                    enabled = updateState.phase != com.heating.repair.data.update.UpdatePhase.CHECKING &&
                        updateState.phase != com.heating.repair.data.update.UpdatePhase.DOWNLOADING &&
                        updateState.phase != com.heating.repair.data.update.UpdatePhase.VERIFYING
                ) { Text("检查更新") }
                if (updateState.update != null) {
                    OutlinedButton(onClick = { app.graph.updateManager.showDialog() }) { Text("查看新版本") }
                }
            }
            Text(
                text = "更新会从当前同步地址的服务器下载并校验（SHA-256 与签名证书）；升级不会清除工单、历史或绑定。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            SectionLabel("关于")
            Text(
                text = "工单助手 ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = "当前工单 $activeCount 条 · 数据库 v${AppDatabase.DB_VERSION} · 设备 ${app.graph.deviceId.take(8)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "这个人很懒什么也没留下",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(24.dp))
        }
    }
}
