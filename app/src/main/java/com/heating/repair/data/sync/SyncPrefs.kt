package com.heating.repair.data.sync

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.security.SecureRandom
import java.util.Base64

/** 同步配置与状态（本地保存） */
class SyncPrefs(context: Context) : SyncStateStore {

    private val prefs = context.getSharedPreferences("sync_prefs", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(load())
    override val state: StateFlow<SyncState> = _state

    data class SyncState(
        val enabled: Boolean = false,
        val baseUrl: String = "",
        val token: String = "",
        val operatorName: String = "",
        val serverId: String = "",
        val lastSeq: Long = 0,
        val lastSyncAt: Long = 0,
        val lastError: String = "",
        /** 最近一次同步合并了多少条冲突（等待用户查看/确认） */
        val conflictCount: Int = 0,
        val conflictIds: List<String> = emptyList(),
        val conflictAt: Long = 0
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
        lastError = prefs.getString(KEY_ERROR, "").orEmpty(),
        conflictCount = prefs.getInt(KEY_CONFLICT_COUNT, 0),
        conflictIds = prefs.getString(KEY_CONFLICT_IDS, "").orEmpty()
            .split(',').map { it.trim() }.filter { it.isNotEmpty() },
        conflictAt = prefs.getLong(KEY_CONFLICT_AT, 0L)
    )

    fun setEnabled(enabled: Boolean) = update { it.copy(enabled = enabled) }

    fun setBaseUrl(url: String) = update { it.copy(baseUrl = url.trim().trimEnd('/')) }

    /** 绑定成功：记住操作人 + 机器码（deviceId 已在本地持久化） */
    override fun saveBind(baseUrl: String, token: String, operatorName: String, serverId: String) =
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

    override fun setLastSeq(seq: Long) = update { it.copy(lastSeq = seq) }

    override fun markSynced(at: Long) =
        update { it.copy(lastSyncAt = at, lastError = "") }

    override fun setError(message: String) = update { it.copy(lastError = message) }

    /** 记录本轮同步中发生冲突并已自动合并的工单（等用户查看/确认） */
    override fun recordConflicts(ids: List<String>) {
        val distinct = ids.distinct()
        if (distinct.isEmpty()) return
        update {
            it.copy(
                conflictCount = distinct.size,
                conflictIds = distinct,
                conflictAt = System.currentTimeMillis()
            )
        }
    }

    override fun clearConflicts() = update {
        it.copy(conflictCount = 0, conflictIds = emptyList(), conflictAt = 0)
    }

    fun unpair() = update {
        it.copy(
            enabled = false, token = "", operatorName = "", serverId = "", lastSeq = 0, lastError = "",
            conflictCount = 0, conflictIds = emptyList(), conflictAt = 0
        )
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
            .putInt(KEY_CONFLICT_COUNT, next.conflictCount)
            .putString(KEY_CONFLICT_IDS, next.conflictIds.joinToString(","))
            .putLong(KEY_CONFLICT_AT, next.conflictAt)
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
        const val KEY_CONFLICT_COUNT = "conflict_count"
        const val KEY_CONFLICT_IDS = "conflict_ids"
        const val KEY_CONFLICT_AT = "conflict_at"
    }
}
