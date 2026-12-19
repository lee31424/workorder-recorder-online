package com.heating.repair.data.update

import com.heating.repair.data.sync.normalizeSyncUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 更新中心网络访问：只读 GET（不需要登录），沿用同步设置里的 NAS 地址。
 * 上传/发布/撤回只在服务端管理后台做，App 里没有任何写入口。
 */
class UpdateApi(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** 返回 null = 服务端暂无可更新版本（404）；网络/HTTP 错误以失败返回 */
    suspend fun latest(baseUrl: String): Result<AppLatestDto?> = withContext(Dispatchers.IO) {
        runCatching {
            val request = Request.Builder().url("${normalizeSyncUrl(baseUrl)}/v1/app/latest").get().build()
            client.newCall(request).execute().use { response ->
                when (response.code) {
                    200 -> {
                        val dto = json.decodeFromString(AppLatestDto.serializer(), response.body?.string().orEmpty())
                        if (dto.versionCode <= 0 || !AppUpdatePolicy.isSha256Format(dto.sha256)) {
                            throw IOException("服务器返回的版本信息不完整")
                        }
                        dto
                    }
                    404 -> null
                    else -> throw IOException("HTTP ${response.code}")
                }
            }
        }
    }

    /**
     * 下载 APK 到 dest。已有部分文件时用 Range 尝试断点续传；服务器不支持 Range（返回 200）则从头下载。
     * 返回下载完成后文件的字节数（不在这里做哈希校验，由调用者校验）。
     */
    suspend fun download(
        baseUrl: String,
        downloadPath: String,
        dest: File,
        expectedSize: Long,
        onProgress: (downloaded: Long, total: Long) -> Unit
    ): Result<Long> = withContext(Dispatchers.IO) {
        runCatching {
            dest.parentFile?.mkdirs()
            var existing = if (dest.isFile) dest.length() else 0L
            if (existing > expectedSize) {
                dest.delete()
                existing = 0L
            }
            val builder = Request.Builder()
                .url("${normalizeSyncUrl(baseUrl)}${downloadPath}")
                .get()
            if (existing > 0) builder.header("Range", "bytes=$existing-")
            client.newCall(builder.build()).execute().use { response ->
                if (response.code == 416) throw IOException("续传位置无效（416）")
                if (response.code != 200 && response.code != 206) throw IOException("HTTP ${response.code}")
                val append = existing > 0 && response.code == 206
                if (!append) existing = 0L // 服务器不支持续传 → 整包重下
                val body = response.body ?: throw IOException("空响应")
                body.byteStream().use { input ->
                    FileOutputStream(dest, append).use { out ->
                        val buf = ByteArray(32 * 1024)
                        var written = existing
                        var lastReport = 0L
                        onProgress(written, expectedSize)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            written += n
                            if (written - lastReport >= 128 * 1024 || written == expectedSize) {
                                lastReport = written
                                onProgress(written, expectedSize)
                            }
                        }
                        onProgress(written, expectedSize)
                        written
                    }
                }
            }
        }
    }
}
