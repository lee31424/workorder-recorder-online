package com.heating.repair.data.sync

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.security.SecureRandom
import java.util.Base64

/** 同步配置与状态（本地保存） */
class SyncPrefs(context: Context) {

    private val prefs = context.getSharedPreferences("sync_prefs", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load())
    val state: StateFlow<SyncState> = _state

    data class SyncState(
        val enabled: Boolean = false,
        val baseUrl: String = "",
        val token: String = "",
        val operatorName: String = "",
        val serverId: String = "",
        val lastSeq: Long = 0,
        val lastSyncAt: Long = 0,
        val lastError: String = ""
    ) {
        val paired: Boolean get() = token.isNotBlank() && baseUrl.isNotBlank() && operatorName.isNotBlank()
    }

    private fun load(): SyncState = SyncState(
        enabled = prefs.getBoolean(KEY_ENABLED, false),
        baseUrl = prefs.getString(KEY_BASE_URL, "").orEmpty(),
        token = prefs.getString(KEY_TOKEN, "").orEmpty(),
        operatorName = prefs.getString(KEY_OPERATOR, "")
            .orEmpty()
            .ifBlank { prefs.getString("account", "").orEmpty() },
        serverId = prefs.getString(KEY_SERVER_ID, "").orEmpty(),
        lastSeq = prefs.getLong(KEY_LAST_SEQ, 0L),
        lastSyncAt = prefs.getLong(KEY_LAST_SYNC, 0L),
        lastError = prefs.getString(KEY_ERROR, "").orEmpty()
    )

    fun setEnabled(enabled: Boolean) = update { it.copy(enabled = enabled) }

    fun setBaseUrl(url: String) = update { it.copy(baseUrl = url.trim().trimEnd('/')) }

    /** 绑定成功：记住操作人 + 机器码（deviceId 已在本地持久化） */
    fun saveBind(baseUrl: String, token: String, operatorName: String, serverId: String) =
        update {
            it.copy(
                enabled = true,
                baseUrl = baseUrl.trim().trimEnd('/'),
                token = token,
                operatorName = operatorName,
                serverId = serverId,
                lastError = ""
            )
        }

    fun setLastSeq(seq: Long) = update { it.copy(lastSeq = seq) }

    fun markSynced(at: Long = System.currentTimeMillis()) =
        update { it.copy(lastSyncAt = at, lastError = "") }

    fun setError(message: String) = update { it.copy(lastError = message) }

    fun unpair() = update {
        it.copy(enabled = false, token = "", operatorName = "", serverId = "", lastSeq = 0, lastError = "")
    }

    /**
     * 本机安装的绑定申请密钥（32 字节随机，Base64URL）。
     * 首次申请时生成并持久化；之后所有重复提交、重启、更换操作人都复用同一个密钥。
     * 只在清除应用数据/卸载后才会换新；不随"解除绑定"或"绑定成功"清除。
     */
    @Synchronized
    fun bindRequestKey(): String {
        val existing = prefs.getString(KEY_BIND_REQUEST_KEY, "").orEmpty()
        if (existing.isNotBlank()) return existing
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val created = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        prefs.edit().putString(KEY_BIND_REQUEST_KEY, created).apply()
        return created
    }

    private fun update(transform: (SyncState) -> SyncState) {
        val next = transform(_state.value)
        prefs.edit()
            .putBoolean(KEY_ENABLED, next.enabled)
            .putString(KEY_BASE_URL, next.baseUrl)
            .putString(KEY_TOKEN, next.token)
            .putString(KEY_OPERATOR, next.operatorName)
            .putString(KEY_SERVER_ID, next.serverId)
            .putLong(KEY_LAST_SEQ, next.lastSeq)
            .putLong(KEY_LAST_SYNC, next.lastSyncAt)
            .putString(KEY_ERROR, next.lastError)
            .apply()
        _state.value = next
    }

    private companion object {
        const val KEY_ENABLED = "enabled"
        const val KEY_BASE_URL = "base_url"
        const val KEY_TOKEN = "token"
        const val KEY_OPERATOR = "operator"
        const val KEY_SERVER_ID = "server_id"
        const val KEY_LAST_SEQ = "last_seq"
        const val KEY_LAST_SYNC = "last_sync_at"
        const val KEY_ERROR = "last_error"
        const val KEY_BIND_REQUEST_KEY = "bind_request_key"
    }
}
