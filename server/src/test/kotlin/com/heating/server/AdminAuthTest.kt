package com.heating.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AdminAuthTest {

    @Test
    fun `会话创建 过期 销毁`() {
        var now = 1_000_000L
        val auth = AdminAuth(secureCookie = true) { now }
        val (id, session) = auth.newSession()
        assertNotNull(auth.session(id))
        assertEquals(session.csrf, auth.session(id)?.csrf)
        assertFalse(session.csrf.isBlank())
        assertEquals(AdminAuth.SESSION_TTL_SECONDS.toLong(), (session.expiresAt - now) / 1000)

        now += AdminAuth.SESSION_TTL_SECONDS * 1000L + 1
        assertNull(auth.session(id))

        val (id2, _) = auth.newSession()
        assertNotNull(auth.session(id2))
        auth.destroy(id2)
        assertNull(auth.session(id2))

        val (id3, _) = auth.newSession()
        auth.destroyAll()
        assertNull(auth.session(id3))
    }

    @Test
    fun `登录失败达到阈值后锁定 成功后清零`() {
        var now = 2_000_000L
        val auth = AdminAuth(secureCookie = false) { now }
        val ip = "192.168.5.9"
        repeat(4) { auth.recordFailure(ip) }
        assertNull(auth.lockRemaining(ip))
        auth.recordFailure(ip)
        val remaining = auth.lockRemaining(ip)
        assertNotNull(remaining)
        assertTrue(remaining in 1..(10 * 60 * 1000L))

        // 锁定期内继续失败不会延长/绕过
        auth.recordFailure(ip)
        assertNotNull(auth.lockRemaining(ip))

        // 锁过期后可以再次尝试
        now += remaining + 1
        assertNull(auth.lockRemaining(ip))

        // 其他 IP 不受影响
        auth.recordFailure("192.168.5.10")
        assertNull(auth.lockRemaining("192.168.5.10"))

        // 成功登录清零
        val other = "192.168.5.11"
        repeat(3) { auth.recordFailure(other) }
        auth.recordSuccess(other)
        repeat(4) { auth.recordFailure(other) }
        assertNull(auth.lockRemaining(other))
        auth.recordFailure(other)
        assertNotNull(auth.lockRemaining(other))
    }

    @Test
    fun `HTML 转义覆盖所有危险字符`() {
        val escaped = Html.esc("""<script>alert("x&y's")</script>""")
        assertFalse(escaped.contains("<script>"))
        assertEquals(
            "&lt;script&gt;alert(&quot;x&amp;y&#39;s&quot;)&lt;/script&gt;",
            escaped
        )
        // 旧格式里的盐与哈希也不应引入特殊字符问题
        assertEquals("正常文本 123", Html.esc("正常文本 123"))
    }
}
