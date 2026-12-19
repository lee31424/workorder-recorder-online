package com.heating.repair.data.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdatePolicyTest {

    @Test
    fun `只有服务端 versionCode 更大才算有新版本`() {
        assertTrue(AppUpdatePolicy.isNewer(23, 22))
        assertFalse(AppUpdatePolicy.isNewer(22, 22))
        assertFalse(AppUpdatePolicy.isNewer(21, 22))
        assertFalse(AppUpdatePolicy.isNewer(0, 22))
    }

    @Test
    fun `自动检查受 6 小时间隔限制 手动不受限`() {
        val now = 1_800_000_000_000L
        assertTrue(AppUpdatePolicy.shouldAutoCheck(0, now))
        assertFalse(AppUpdatePolicy.shouldAutoCheck(now - 60_000, now))
        assertFalse(AppUpdatePolicy.shouldAutoCheck(now - AppUpdatePolicy.AUTO_CHECK_INTERVAL_MS + 1, now))
        assertTrue(AppUpdatePolicy.shouldAutoCheck(now - AppUpdatePolicy.AUTO_CHECK_INTERVAL_MS, now))
        assertTrue(AppUpdatePolicy.shouldAutoCheck(now + 1000, now)) // 时钟回拨也不永久卡住
    }

    @Test
    fun `SHA-256 与标准测试向量一致`() {
        assertEquals(
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            AppUpdatePolicy.sha256Hex("abc".toByteArray())
        )
        assertEquals(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
            AppUpdatePolicy.sha256Hex(ByteArray(0))
        )
    }

    @Test
    fun `SHA-256 格式校验`() {
        assertTrue(AppUpdatePolicy.isSha256Format("a".repeat(64)))
        assertTrue(AppUpdatePolicy.isSha256Format("ABCDEF0123456789".repeat(4)))
        assertFalse(AppUpdatePolicy.isSha256Format("a".repeat(63)))
        assertFalse(AppUpdatePolicy.isSha256Format("g".repeat(64)))
        assertFalse(AppUpdatePolicy.isSha256Format(""))
    }

    @Test
    fun `字节大小格式化`() {
        assertEquals("512 B", AppUpdatePolicy.formatBytes(512))
        assertEquals("1.0 KB", AppUpdatePolicy.formatBytes(1024))
        assertEquals("1.50 MB", AppUpdatePolicy.formatBytes(1024 * 1024 * 3 / 2))
    }
}
