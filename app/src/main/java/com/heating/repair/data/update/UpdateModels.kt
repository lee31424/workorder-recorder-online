package com.heating.repair.data.update

import kotlinx.serialization.Serializable
import java.io.File
import java.security.MessageDigest

/** 服务端 /v1/app/latest 返回的已发布版本信息 */
@Serializable
data class AppLatestDto(
    val versionCode: Int = 0,
    val versionName: String = "",
    val notes: String = "",
    val mandatory: Boolean = false,
    val size: Long = 0,
    val sha256: String = "",
    val publishedAt: Long = 0,
    val downloadPath: String = ""
)

enum class UpdatePhase { IDLE, CHECKING, UPTODATE, AVAILABLE, DOWNLOADING, VERIFYING, READY, FAILED, NOT_CONFIGURED }

data class UpdateUiState(
    val phase: UpdatePhase = UpdatePhase.IDLE,
    val update: AppLatestDto? = null,
    val progress: Int = 0,
    val downloadedBytes: Long = 0,
    val totalBytes: Long = 0,
    val message: String = "",
    val dialogVisible: Boolean = false,
    val lastCheckedAt: Long = 0
)

/** 更新检查的纯策略（可 JVM 单测）：版本比较、自动检查节流、哈希、大小格式化 */
object AppUpdatePolicy {
    /** 自动检查最小间隔：6 小时（手动检查不受限） */
    const val AUTO_CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000

    fun isNewer(remoteCode: Int, localCode: Int): Boolean = remoteCode > localCode

    fun shouldAutoCheck(
        lastCheckedAt: Long,
        now: Long,
        intervalMs: Long = AUTO_CHECK_INTERVAL_MS
    ): Boolean {
        if (lastCheckedAt <= 0L) return true
        val elapsed = now - lastCheckedAt
        // 时钟回拨（elapsed<0）时允许检查，避免永久卡住不检查
        return elapsed < 0 || elapsed >= intervalMs
    }

    fun isSha256Format(value: String): Boolean = value.length == 64 && value.all { it in "0123456789abcdefABCDEF" }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun formatBytes(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> String.format(java.util.Locale.US, "%.1f KB", bytes / 1024.0)
        else -> String.format(java.util.Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0))
    }
}
