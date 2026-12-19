package com.heating.repair.data.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import java.io.File

/**
 * 下载后的 APK 校验：SHA-256、包名、versionCode、签名证书（必须与当前安装版本一致）。
 * 任一不通过都拒绝调用系统安装程序。
 */
object ApkVerifier {

    data class Result(val ok: Boolean, val message: String)

    private fun flags(): Int =
        if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
        else @Suppress("DEPRECATION") PackageManager.GET_SIGNATURES

    private fun certDigests(info: PackageInfo): Set<String> {
        val certs: List<ByteArray> = if (Build.VERSION.SDK_INT >= 28) {
            info.signingInfo?.apkContentsSigners?.map { it.toByteArray() } ?: emptyList()
        } else {
            @Suppress("DEPRECATION")
            info.signatures?.map { it.toByteArray() } ?: emptyList()
        }
        return certs.map { AppUpdatePolicy.sha256Hex(it) }.toSet()
    }

    /** 当前已安装 App（context.packageName）的签名证书 SHA-256 集合 */
    fun currentSignerSha256s(context: Context): Set<String> {
        val pm = context.packageManager
        val info = pm.getPackageInfo(context.packageName, flags())
        return certDigests(info)
    }

    fun verifyDownloadedApk(
        context: Context,
        apkPath: String,
        expectedSha256: String,
        expectedVersionCode: Int,
        expectedPackage: String = context.packageName
    ): Result {
        val file = File(apkPath)
        if (!file.isFile) return Result(false, "安装包文件不存在")
        val actualSha = runCatching { AppUpdatePolicy.sha256Hex(file) }.getOrNull()
            ?: return Result(false, "读取安装包失败")
        if (!actualSha.equals(expectedSha256, ignoreCase = true)) {
            return Result(false, "SHA-256 校验失败，已拒绝安装")
        }
        val pm = context.packageManager
        val archive = runCatching { pm.getPackageArchiveInfo(apkPath, flags()) }.getOrNull()
            ?: return Result(false, "无法解析安装包")
        if (archive.packageName != expectedPackage) {
            return Result(false, "安装包包名不一致，已拒绝安装")
        }
        val archiveVersion = if (Build.VERSION.SDK_INT >= 28) {
            archive.longVersionCode
        } else {
            @Suppress("DEPRECATION") archive.versionCode.toLong()
        }
        if (archiveVersion != expectedVersionCode.toLong()) {
            return Result(false, "安装包版本号与发布信息不一致，已拒绝安装")
        }
        val newSigners = certDigests(archive)
        if (newSigners.isEmpty()) return Result(false, "无法读取新安装包的签名证书")
        val currentSigners = runCatching { currentSignerSha256s(context) }.getOrNull().orEmpty()
        if (currentSigners.isEmpty()) return Result(false, "无法读取当前应用的签名证书")
        if (!signersMatch(newSigners, currentSigners)) {
            return Result(false, "安装包签名证书与当前版本不一致，已拒绝安装")
        }
        return Result(true, "校验通过")
    }

    /** 新旧签名证书集合必须非空且完全一致（支持多签名；任一方为空视为无法确认，拒绝） */
    fun signersMatch(newSigners: Set<String>, currentSigners: Set<String>): Boolean =
        newSigners.isNotEmpty() && currentSigners.isNotEmpty() && newSigners == currentSigners
}
