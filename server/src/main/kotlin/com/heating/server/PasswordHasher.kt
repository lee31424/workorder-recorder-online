package com.heating.server

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

/**
 * 管理口令哈希：
 * - 新格式：PBKDF2-HMAC-SHA256，600000 次迭代，16 字节盐，32 字节输出
 *   存为 pbkdf2-sha256$<iterations>$<saltBase64Url>$<hashBase64Url>
 * - 旧格式：<salt>:<sha256hex>（历史数据，继续可验证；登录成功后由调用方升级）
 */
object PasswordHasher {

    private const val PREFIX = "pbkdf2-sha256$"
    private const val ITERATIONS = 600_000
    private const val KEY_LENGTH_BITS = 256
    private const val SALT_BYTES = 16
    private const val MAX_ITERATIONS = 2_000_000

    fun isModern(record: String): Boolean = record.startsWith(PREFIX)

    fun hash(password: String): String {
        val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
        val derived = derive(password, salt, ITERATIONS)
        return PREFIX + ITERATIONS + "$" + enc(salt) + "$" + enc(derived)
    }

    /** 校验口令；支持新旧格式。 */
    fun verify(password: String, record: String): Boolean {
        if (isModern(record)) {
            val parts = record.split('$')
            if (parts.size != 4) return false
            val iterations = parts[1].toIntOrNull() ?: return false
            if (iterations !in 1..MAX_ITERATIONS) return false
            val salt = runCatching { dec(parts[2]) }.getOrNull() ?: return false
            val expected = runCatching { dec(parts[3]) }.getOrNull() ?: return false
            val actual = derive(password, salt, iterations)
            return MessageDigest.isEqual(actual, expected)
        }
        // 旧格式：salt:sha256hex
        val idx = record.indexOf(':')
        if (idx <= 0 || idx >= record.length - 1) return false
        val salt = record.substring(0, idx)
        val expected = record.substring(idx + 1)
        val actual = sha256Hex(salt + password)
        return constantTimeEquals(actual, expected)
    }

    fun constantTimeEquals(a: String, b: String): Boolean =
        MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

    fun sha256Hex(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun derive(password: String, salt: ByteArray, iterations: Int): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, KEY_LENGTH_BITS)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }

    private fun enc(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun dec(text: String): ByteArray = Base64.getUrlDecoder().decode(text)
}
