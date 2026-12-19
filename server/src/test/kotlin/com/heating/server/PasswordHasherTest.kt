package com.heating.server

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PasswordHasherTest {

    private fun legacyHash(salt: String, password: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest((salt + password).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    @Test
    fun `新格式哈希可验证且格式正确`() {
        val record = PasswordHasher.hash("correct horse battery staple")
        assertTrue(PasswordHasher.isModern(record))
        assertTrue(record.startsWith("pbkdf2-sha256\$600000\$"))
        assertTrue(PasswordHasher.verify("correct horse battery staple", record))
        assertFalse(PasswordHasher.verify("wrong password", record))
        // 盐随机：同一口令两次哈希不同
        assertFalse(record == PasswordHasher.hash("correct horse battery staple"))
    }

    @Test
    fun `旧格式继续可验证且被识别为非新格式`() {
        val legacy = "abcd1234:" + legacyHash("abcd1234", "lee-pass-123")
        assertFalse(PasswordHasher.isModern(legacy))
        assertTrue(PasswordHasher.verify("lee-pass-123", legacy))
        assertFalse(PasswordHasher.verify("nope", legacy))
        assertFalse(PasswordHasher.verify("lee-pass-123", "garbage-without-colon"))
    }

    @Test
    fun `常量时间比较只对相同内容返回 true`() {
        assertTrue(PasswordHasher.constantTimeEquals("abc123", "abc123"))
        assertFalse(PasswordHasher.constantTimeEquals("abc123", "abc124"))
        assertFalse(PasswordHasher.constantTimeEquals("abc", "abcd"))
    }
}
