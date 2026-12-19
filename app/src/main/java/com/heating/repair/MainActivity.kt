package com.heating.repair

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.heating.repair.ui.nav.AppNavHost
import com.heating.repair.ui.nav.shouldShowImport
import com.heating.repair.ui.theme.HeatingRepairTheme
import com.heating.repair.ui.update.UpdateDialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle

class MainActivity : ComponentActivity() {

    /** 从微信分享进来的文本；null 表示普通启动 */
    private var sharedText by mutableStateOf<String?>(null)

    /** 需要在 UI 上自动弹出的剪贴板文本 */
    private var clipboardText by mutableStateOf<String?>(null)

    private val clipboardPrefs by lazy {
        getSharedPreferences("clipboard_prefs", Context.MODE_PRIVATE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sharedText = extractSharedText(intent)
        val app = applicationContext as HeatingApp
        setContent {
            val themeMode by app.graph.theme.mode.collectAsState()
            val updateState by app.graph.updateManager.state.collectAsStateWithLifecycle()
            HeatingRepairTheme(mode = themeMode) {
                AppNavHost(
                    sharedText = sharedText,
                    clipboardText = clipboardText,
                    onClipboardConsumed = { clipboardText = null }
                )
                UpdateDialog(
                    state = updateState,
                    onDownload = { app.graph.updateManager.downloadAndInstall() },
                    onDismiss = { app.graph.updateManager.dismissDialog() }
                )
            }
        }
        startLiveSync()
    }

    /** 前台准实时同步：长轮询服务端，一有变更立刻拉取；只允许一份，重复启动会堆积请求 */
    private var liveSyncStarted = false

    private fun startLiveSync() {
        if (liveSyncStarted) return
        liveSyncStarted = true
        val graph = (applicationContext as HeatingApp).graph
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (isActive) {
                    // 未绑定同步时直接睡一会儿，不发无意义的请求
                    val state = graph.syncPrefs.state.value
                    if (!state.enabled || !state.paired) {
                        kotlinx.coroutines.delay(5_000)
                        continue
                    }
                    val changed = runCatching { graph.syncEngine.waitForChange(15) }
                        .getOrDefault(false)
                    runCatching { if (changed) graph.syncEngine.syncNow() }
                    // 服务端有并发上限时会立即返回，这里退避一下避免空转
                    kotlinx.coroutines.delay(2_000)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 回前台：读剪贴板 + 后台同步一次
        window.decorView.post { checkClipboard() }
        (applicationContext as HeatingApp).graph.syncInBackground()
    }



    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sharedText = extractSharedText(intent)
    }

    /**
     * 每次回到前台都读一次剪贴板：
     * - 与「上一次读取到的内容」一致 → 不处理
     * - 内容不像报修信息 → 不弹
     * - 只有既是新内容、又像报修信息，才弹确认页
     */
    private fun checkClipboard() {
        // 这次是「分享进来」的，不重复弹
        if (extractSharedText(intent) != null) return

        val text = runCatching {
            val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            manager.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString()
        }.getOrNull()

        if (text.isNullOrBlank()) return

        val lastRead = clipboardPrefs.getString(KEY_LAST_CLIPBOARD, null)
        // 无论是否像报修信息，都记为「已读取」，避免下次重复判断
        if (text != lastRead) {
            clipboardPrefs.edit().putString(KEY_LAST_CLIPBOARD, text).apply()
        }

        if (shouldShowImport(text, lastRead)) {
            clipboardText = text
        }
    }

    private fun extractSharedText(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_SEND) return null
        if (intent.type != "text/plain") return null
        return intent.getStringExtra(Intent.EXTRA_TEXT)?.takeIf { it.isNotBlank() }
    }

    private companion object {
        const val KEY_LAST_CLIPBOARD = "last_clipboard_text"
    }
}
