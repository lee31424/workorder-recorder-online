package com.heating.repair.ui.update

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.heating.repair.data.update.AppUpdatePolicy
import com.heating.repair.data.update.UpdatePhase
import com.heating.repair.data.update.UpdateUiState
import com.heating.repair.util.TimeFormat

/** 发现新版本时的弹窗：版本号、更新说明、发布时间、大小、下载进度、强制/普通提示 */
@Composable
fun UpdateDialog(
    state: UpdateUiState,
    onDownload: () -> Unit,
    onDismiss: () -> Unit
) {
    val info = state.update ?: return
    if (!state.dialogVisible) return
    val busy = state.phase == UpdatePhase.DOWNLOADING || state.phase == UpdatePhase.VERIFYING
    val mandatory = info.mandatory
    AlertDialog(
        onDismissRequest = { if (!mandatory && !busy) onDismiss() },
        title = {
            Text(
                "发现新版本 v${info.versionName}" + if (mandatory) "（强制更新）" else ""
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "当前版本 ${com.heating.repair.BuildConfig.VERSION_NAME} · 新版本 ${info.versionCode}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    "发布时间 ${TimeFormat.full(info.publishedAt)} · 大小 ${AppUpdatePolicy.formatBytes(info.size)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    if (info.notes.isBlank()) "（没有填写更新说明）" else info.notes,
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    if (mandatory) "这是强制更新，安装完成后才能继续使用。"
                    else "可稍后更新，不影响当前使用；升级不会影响本机工单与同步设置。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (busy || state.phase == UpdatePhase.READY) {
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(
                        progress = { if (state.phase == UpdatePhase.VERIFYING) 1f else state.progress / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        when (state.phase) {
                            UpdatePhase.DOWNLOADING -> "正在下载 ${state.progress}%（${AppUpdatePolicy.formatBytes(state.downloadedBytes)} / ${AppUpdatePolicy.formatBytes(state.totalBytes)}）"
                            UpdatePhase.VERIFYING -> "正在校验安装包…"
                            else -> "安装包校验通过"
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                if (state.phase == UpdatePhase.FAILED && state.message.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                if (state.phase == UpdatePhase.READY && state.message.isNotBlank()) {
                    Spacer(Modifier.height(8.dp))
                    Text(state.message, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && state.phase != UpdatePhase.CHECKING,
                onClick = onDownload
            ) {
                Text(
                    when (state.phase) {
                        UpdatePhase.DOWNLOADING -> "下载中…"
                        UpdatePhase.VERIFYING -> "校验中…"
                        UpdatePhase.FAILED -> "重试"
                        UpdatePhase.READY -> "重新安装"
                        else -> "下载并安装"
                    }
                )
            }
        },
        dismissButton = {
            if (!mandatory && !busy) {
                TextButton(onClick = onDismiss) { Text("稍后") }
            }
        }
    )
}
