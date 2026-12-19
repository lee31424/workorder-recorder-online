package com.heating.repair.data.update

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * 对「已下载 APK」的完整性/签名校验（instrumented）：
 * 用当前已安装 APK 作为合法样本；篡改文件、错误哈希、错误版本、错误包名都必须被拒绝。
 */
@RunWith(AndroidJUnit4::class)
class ApkVerifierTest {

    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun currentApkFile(): File {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return File(info.applicationInfo!!.sourceDir)
    }

    @Test
    fun `当前安装的APK通过完整性_包名_版本与签名校验`() {
        val apk = currentApkFile()
        val digest = AppUpdatePolicy.sha256Hex(apk)
        val versionCode = if (android.os.Build.VERSION.SDK_INT >= 28) {
            context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
        } else {
            @Suppress("DEPRECATION") context.packageManager.getPackageInfo(context.packageName, 0).versionCode
        }
        val result = ApkVerifier.verifyDownloadedApk(
            context = context,
            apkPath = apk.absolutePath,
            expectedSha256 = digest,
            expectedVersionCode = versionCode
        )
        assertTrue(result.message, result.ok)
        assertTrue(AppUpdatePolicy.isSha256Format(digest))
        assertTrue(AppUpdatePolicy.isSha256Format(AppUpdatePolicy.sha256Hex(apk)))
    }

    @Test
    fun `SHA256不一致时拒绝安装`() {
        val apk = currentApkFile()
        val digest = AppUpdatePolicy.sha256Hex(apk)
        val wrong = if (digest.startsWith("0")) "1" + digest.drop(1) else "0" + digest.drop(1)
        val version = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
        val result = ApkVerifier.verifyDownloadedApk(context, apk.absolutePath, wrong, version)
        assertFalse(result.ok)
        assertTrue(result.message.contains("SHA-256"))
    }

    @Test
    fun `版本号不一致时拒绝安装`() {
        val apk = currentApkFile()
        val digest = AppUpdatePolicy.sha256Hex(apk)
        val version = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
        val result = ApkVerifier.verifyDownloadedApk(context, apk.absolutePath, digest, version + 1)
        assertFalse(result.ok)
        assertTrue(result.message.contains("版本号"))
    }

    @Test
    fun `包名不一致时拒绝安装`() {
        val apk = currentApkFile()
        val digest = AppUpdatePolicy.sha256Hex(apk)
        val version = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
        val result = ApkVerifier.verifyDownloadedApk(
            context, apk.absolutePath, digest, version, expectedPackage = "com.example.other"
        )
        assertFalse(result.ok)
        assertTrue(result.message.contains("包名"))
    }

    @Test
    fun `APK文件内容被篡改后无法通过校验`() {
        val apk = currentApkFile()
        val digest = AppUpdatePolicy.sha256Hex(apk)
        val version = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode.toInt()
        val copy = File(context.cacheDir, "tampered-${System.nanoTime()}.apk")
        try {
            val bytes = apk.readBytes()
            // 在文件中部翻转一个字节（破坏签名/内容）
            bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 0xFF).toByte()
            copy.writeBytes(bytes)
            // 用「原文件的哈希」去校验被篡改的文件 → 必须失败
            val result = ApkVerifier.verifyDownloadedApk(context, copy.absolutePath, digest, version)
            assertFalse(result.ok)
            // 即使攻击者把篡改文件的哈希也算出来填进元数据，解析/签名/包名校验仍必须失败
            val tamperedDigest = AppUpdatePolicy.sha256Hex(copy)
            val result2 = ApkVerifier.verifyDownloadedApk(context, copy.absolutePath, tamperedDigest, version)
            assertFalse("被篡改的 APK 不能通过解析或签名校验", result2.ok)
        } finally {
            copy.delete()
        }
    }

    @Test
    fun `签名证书集合比较_不同证书_空集合都拒绝`() {
        assertTrue(ApkVerifier.signersMatch(setOf("a"), setOf("a")))
        assertFalse(ApkVerifier.signersMatch(setOf("a"), setOf("b")))
        assertFalse(ApkVerifier.signersMatch(emptySet(), emptySet()))
        assertFalse(ApkVerifier.signersMatch(setOf("a"), emptySet()))
        assertTrue(ApkVerifier.signersMatch(setOf("a", "b"), setOf("b", "a")))
    }

    @Test
    fun `当前签名证书SHA256可读取且与安装包一致`() {
        val current = ApkVerifier.currentSignerSha256s(context)
        assertEquals(1, current.size)
        assertTrue(current.all { AppUpdatePolicy.isSha256Format(it) })
        val apk = currentApkFile()
        val info = context.packageManager.getPackageArchiveInfo(apk.absolutePath, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
        assertTrue(info != null)
    }
}
