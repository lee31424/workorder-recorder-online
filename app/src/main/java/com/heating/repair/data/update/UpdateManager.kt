package com.heating.repair.data.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.heating.repair.BuildConfig
import com.heating.repair.data.sync.SyncPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 更新中心客户端：检查（启动自动 + 手动）、下载（可续传）、校验、调用系统安装程序。
 * 检查使用同步设置里的 NAS 地址，不需要登录；失败不影响 App 正常使用。
 */
class UpdateManager(
    private val context: Context,
    private val prefs: SyncPrefs,
    private val api: UpdateApi,
    private val scope: CoroutineScope,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val sp = context.getSharedPreferences("update_prefs", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(UpdateUiState(lastCheckedAt = sp.getLong(KEY_LAST_CHECK, 0L)))
    val state: StateFlow<UpdateUiState> = _state
    private var job: Job? = null

    /** 启动自动检查：距上次检查不足 6 小时则跳过；没有配置服务器就安静跳过 */
    fun autoCheck() {
        if (!AppUpdatePolicy.shouldAutoCheck(sp.getLong(KEY_LAST_CHECK, 0L), clock())) return
        if (prefs.state.value.baseUrl.isBlank()) return
        checkForUpdate(manual = false)
    }

    fun checkForUpdate(manual: Boolean) {
        val phase = _state.value.phase
        if (phase == UpdatePhase.CHECKING || phase == UpdatePhase.DOWNLOADING || phase == UpdatePhase.VERIFYING) {
            if (manual) _state.update { it.copy(message = "正在检查或下载，请稍候…") }
            return
        }
        val baseUrl = prefs.state.value.baseUrl.trim()
        if (baseUrl.isBlank()) {
            _state.update {
                it.copy(
                    phase = UpdatePhase.NOT_CONFIGURED,
                    message = "请先在「同步设置」里填写 NAS 地址",
                    lastCheckedAt = clock()
                )
            }
            return
        }
        _state.update { it.copy(phase = UpdatePhase.CHECKING, message = "正在检查更新…") }
        job = scope.launch {
            api.latest(baseUrl).fold(
                onSuccess = { latest ->
                    sp.edit().putLong(KEY_LAST_CHECK, clock()).putString(KEY_BASE_URL, baseUrl).apply()
                    val now = clock()
                    when {
                        latest == null -> _state.update {
                            it.copy(
                                phase = UpdatePhase.UPTODATE, update = null, message = "服务器暂无已发布版本",
                                dialogVisible = false, lastCheckedAt = now
                            )
                        }
                        AppUpdatePolicy.isNewer(latest.versionCode, BuildConfig.VERSION_CODE) ->
                            _state.update {
                                it.copy(
                                    phase = UpdatePhase.AVAILABLE, update = latest, message = "",
                                    dialogVisible = true, lastCheckedAt = now, progress = 0
                                )
                            }
                        else -> _state.update {
                            it.copy(
                                phase = UpdatePhase.UPTODATE, update = null,
                                message = "当前已是最新版本（${BuildConfig.VERSION_NAME}）",
                                dialogVisible = false, lastCheckedAt = now
                            )
                        }
                    }
                },
                onFailure = { error ->
                    _state.update {
                        it.copy(
                            phase = UpdatePhase.FAILED,
                            message = "检查更新失败：${error.message ?: "网络不可用"}",
                            lastCheckedAt = clock()
                        )
                    }
                }
            )
        }
    }

    /** 下载 → SHA-256 → 签名/包名/版本 → 调用系统安装程序；失败保留现有 App 与数据 */
    fun downloadAndInstall() {
        val info = _state.value.update ?: return
        val phase = _state.value.phase
        if (phase == UpdatePhase.DOWNLOADING || phase == UpdatePhase.VERIFYING) return
        val baseUrl = prefs.state.value.baseUrl.ifBlank { sp.getString(KEY_BASE_URL, "").orEmpty() }
        if (baseUrl.isBlank()) {
            _state.update { it.copy(phase = UpdatePhase.FAILED, message = "没有可用的服务器地址，请先设置同步地址") }
            return
        }
        _state.update { it.copy(phase = UpdatePhase.DOWNLOADING, progress = 0, message = "") }
        job = scope.launch {
            val dir = File(context.filesDir, "updates").apply { mkdirs() }
            val file = File(dir, "update-${info.versionCode}.apk")
            val complete = file.isFile && file.length() == info.size &&
                runCatching { AppUpdatePolicy.sha256Hex(file) }.getOrNull()?.equals(info.sha256, ignoreCase = true) == true
            if (!complete) {
                val result = api.download(baseUrl, info.downloadPath, file, info.size) { got, total ->
                    _state.update {
                        it.copy(
                            progress = if (total > 0) ((got * 100) / total).toInt().coerceIn(0, 100) else 0,
                            downloadedBytes = got, totalBytes = total
                        )
                    }
                }
                if (result.isFailure) {
                    _state.update {
                        it.copy(
                            phase = UpdatePhase.FAILED,
                            message = "下载失败：${result.exceptionOrNull()?.message ?: "网络异常"}（可点重试继续）"
                        )
                    }
                    return@launch
                }
                val downloaded = result.getOrNull() ?: 0L
                if (downloaded != info.size) {
                    // 保留已下载部分，重试时用 Range 续传；不把不完整文件送去安装
                    _state.update {
                        it.copy(
                            phase = UpdatePhase.FAILED,
                            message = "下载未完成（${AppUpdatePolicy.formatBytes(downloaded)} / ${AppUpdatePolicy.formatBytes(info.size)}），点重试继续"
                        )
                    }
                    return@launch
                }
            } else {
                _state.update { it.copy(progress = 100) }
            }
            _state.update { it.copy(phase = UpdatePhase.VERIFYING, message = "正在校验安装包…") }
            val check = withContext(Dispatchers.IO) {
                ApkVerifier.verifyDownloadedApk(
                    context = context,
                    apkPath = file.absolutePath,
                    expectedSha256 = info.sha256,
                    expectedVersionCode = info.versionCode
                )
            }
            if (!check.ok) {
                runCatching { file.delete() }
                _state.update { it.copy(phase = UpdatePhase.FAILED, message = check.message) }
                return@launch
            }
            _state.update { it.copy(phase = UpdatePhase.READY, message = "校验通过，正在调用系统安装程序…") }
            installApk(file)
        }
    }

    private fun installApk(file: File) {
        val pm = context.packageManager
        if (!pm.canRequestPackageInstalls()) {
            // 需要用户到系统设置里允许「安装未知应用」；设置完回来重新点「下载并安装」即可（已下载的包会复用）
            val intent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { context.startActivity(intent) }
            _state.update {
                it.copy(
                    phase = UpdatePhase.FAILED,
                    message = "请在系统设置中允许本应用安装未知来源应用，然后返回重新点「下载并安装」"
                )
            }
            return
        }
        runCatching {
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val intent = Intent(Intent.ACTION_VIEW)
                .setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        }.onFailure {
            _state.update { state -> state.copy(phase = UpdatePhase.FAILED, message = "无法启动系统安装程序：${it.message}") }
        }
    }

    /** 普通更新可以点「稍后」关闭弹窗；强制更新不允许关闭 */
    fun dismissDialog() {
        val current = _state.value
        if (current.update?.mandatory == true) return
        _state.update { it.copy(dialogVisible = false) }
    }

    fun showDialog() {
        _state.update { if (it.update != null) it.copy(dialogVisible = true) else it }
    }

    private companion object {
        const val KEY_LAST_CHECK = "last_check_at"
        const val KEY_BASE_URL = "last_base_url"
    }
}
