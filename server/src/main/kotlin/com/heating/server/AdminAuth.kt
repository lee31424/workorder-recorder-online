package com.heating.server

import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap

/**
 * 后台登录安全的小工具：内存会话、CSRF、登录失败限速、HTML 转义。
 * - 单管理员内部工具：会话放内存，容器重启后需要重新登录。
 * - 登录限速只按服务器实际连接来源 IP 计数，不读取 X-Forwarded-For。
 */
class AdminAuth(
    private val secureCookie: Boolean,
    private val clock: () -> Long = System::currentTimeMillis
) {

    data class Session(val csrf: String, val expiresAt: Long)

    private data class Attempts(
        val windowStart: Long,
        val count: Int,
        val lockedUntil: Long
    )

    private val random = SecureRandom()
    private val sessions = ConcurrentHashMap<String, Session>()
    private val attempts = ConcurrentHashMap<String, Attempts>()

    val isSecureCookie: Boolean get() = secureCookie

    private fun randomToken(bytes: Int): String {
        val buffer = ByteArray(bytes)
        random.nextBytes(buffer)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(buffer)
    }

    fun newSession(): Pair<String, Session> {
        prune()
        val id = randomToken(32)
        val session = Session(csrf = randomToken(24), expiresAt = clock() + SESSION_TTL_MS)
        sessions[id] = session
        return id to session
    }

    fun session(id: String?): Session? {
        if (id.isNullOrBlank()) return null
        val session = sessions[id] ?: return null
        if (session.expiresAt <= clock()) {
            sessions.remove(id)
            return null
        }
        return session
    }

    fun destroy(id: String?) {
        if (!id.isNullOrBlank()) sessions.remove(id)
    }

    fun destroyAll() = sessions.clear()

    /** 返回剩余锁定毫秒数；未锁定返回 null */
    fun lockRemaining(ip: String): Long? {
        val current = attempts[ip] ?: return null
        val remaining = current.lockedUntil - clock()
        return if (remaining > 0) remaining else null
    }

    fun recordFailure(ip: String) {
        val now = clock()
        val old = attempts[ip]
        val next = when {
            old == null -> Attempts(now, 1, 0)
            old.lockedUntil in 1..now -> Attempts(now, 1, 0)
            old.lockedUntil > now -> old
            now - old.windowStart > FAILURE_WINDOW_MS -> Attempts(now, 1, 0)
            else -> {
                val count = old.count + 1
                if (count >= MAX_FAILURES) Attempts(now, 0, now + LOCK_MS)
                else old.copy(count = count)
            }
        }
        attempts[ip] = next
        // 简单封顶，避免被大量来源 IP 刷爆内存
        if (attempts.size > 512) attempts.clear()
    }

    fun recordSuccess(ip: String) {
        attempts.remove(ip)
    }

    private fun prune() {
        val now = clock()
        sessions.entries.removeIf { it.value.expiresAt <= now }
    }

    companion object {
        const val COOKIE_NAME = "admin_session"
        const val CSRF_PARAM = "csrf"
        const val SESSION_TTL_SECONDS = 12 * 60 * 60
        private const val SESSION_TTL_MS = SESSION_TTL_SECONDS * 1000L
        private const val MAX_FAILURES = 5
        private const val FAILURE_WINDOW_MS = 10L * 60 * 1000
        private const val LOCK_MS = 10L * 60 * 1000
    }
}

/** HTML 转义：后台页面所有动态值都必须经过这里。 */
object Html {
    fun esc(text: String): String = buildString(text.length) {
        for (ch in text) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }
}
