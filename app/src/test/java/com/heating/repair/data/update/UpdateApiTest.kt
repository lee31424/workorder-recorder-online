package com.heating.repair.data.update

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** 更新检查 / 下载 / 续传 / 校验 的 JVM 测试（本地真实 HTTP 请求 + OkHttp） */
class UpdateApiTest {

    private lateinit var server: MiniHttpServer
    private lateinit var tempDir: File
    private val api = UpdateApi()
    private var handler: (String, Map<String, String>) -> MiniResponse = { _, _ ->
        MiniResponse(code = 404, body = "{}".toByteArray())
    }

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("update-api-test").toFile()
        server = MiniHttpServer { path, headers -> handler(path, headers) }
    }

    @After
    fun tearDown() {
        server.close()
        tempDir.deleteRecursively()
    }

    private fun baseUrl(): String = "http://127.0.0.1:${server.port}"

    private fun latestJson(code: Int = 23, sha: String = "a".repeat(64), mandatory: Boolean = true): String =
        """{"versionCode":$code,"versionName":"2.0.1","notes":"修复若干问题","mandatory":$mandatory,"size":100,"sha256":"$sha","publishedAt":1700000000000,"downloadPath":"/v1/app/download/$code"}"""

    private fun apk(size: Int = 300_000): ByteArray = ByteArray(size) { ((it * 31 + 7) % 251).toByte() }

    @Test
    fun `latest 解析出已发布版本信息`() = runBlocking {
        handler = { _, _ -> MiniResponse(200, latestJson().toByteArray()) }
        val dto = api.latest(baseUrl()).getOrThrow()
        assertNotNull(dto)
        assertEquals(23, dto!!.versionCode)
        assertEquals("2.0.1", dto.versionName)
        assertEquals("修复若干问题", dto.notes)
        assertTrue(dto.mandatory)
        assertEquals(100L, dto.size)
        assertEquals("a".repeat(64), dto.sha256)
        assertEquals("/v1/app/download/23", dto.downloadPath)
    }

    @Test
    fun `latest 404 表示服务器没有已发布版本 不是错误`() = runBlocking {
        handler = { _, _ -> MiniResponse(404, """{"error":"暂无已发布版本"}""".toByteArray()) }
        val result = api.latest(baseUrl())
        assertTrue(result.isSuccess)
        assertNull(result.getOrNull())
    }

    @Test
    fun `latest 返回不完整哈希时判为失败`() = runBlocking {
        handler = { _, _ -> MiniResponse(200, latestJson(sha = "not-a-sha").toByteArray()) }
        assertTrue(api.latest(baseUrl()).isFailure)
    }

    @Test
    fun `下载完整 APK 并回报进度`() = runBlocking {
        val bytes = apk()
        handler = { path, _ ->
            assertEquals("/v1/app/download/23", path)
            MiniResponse(200, bytes, "application/vnd.android.package-archive")
        }
        val dest = File(tempDir, "update-23.apk")
        val progress = CopyOnWriteArrayList<Pair<Long, Long>>()
        val size = api.download(baseUrl(), "/v1/app/download/23", dest, bytes.size.toLong()) { got, total ->
            progress += got to total
        }.getOrThrow()
        assertEquals(bytes.size.toLong(), size)
        assertArrayEquals(bytes, dest.readBytes())
        assertNull("首次下载不带 Range", server.requests.single().second["range"])
        assertEquals(bytes.size.toLong(), progress.last().first)
        assertEquals(bytes.size.toLong(), progress.last().second)
        assertTrue(progress.size > 1)
    }

    @Test
    fun `已有部分文件时用 Range 续传 只补下剩余部分`() = runBlocking {
        val bytes = apk()
        val split = 120_000
        val rangeSeen = AtomicReference<String?>(null)
        handler = { _, headers ->
            val range = headers["range"]
            rangeSeen.set(range)
            if (range == "bytes=$split-") {
                val rest = bytes.copyOfRange(split, bytes.size)
                MiniResponse(
                    206, rest, "application/vnd.android.package-archive",
                    mapOf("Content-Range" to "bytes $split-${bytes.size - 1}/${bytes.size}")
                )
            } else {
                MiniResponse(200, bytes, "application/vnd.android.package-archive")
            }
        }
        val dest = File(tempDir, "update-23.apk")
        dest.writeBytes(bytes.copyOfRange(0, split))
        val size = api.download(baseUrl(), "/v1/app/download/23", dest, bytes.size.toLong()) { _, _ -> }.getOrThrow()
        assertEquals(bytes.size.toLong(), size)
        assertEquals("bytes=$split-", rangeSeen.get())
        assertArrayEquals("续传后应与完整包完全一致", bytes, dest.readBytes())
    }

    @Test
    fun `服务器不支持 Range 时自动从头下载 不拼接坏前缀`() = runBlocking {
        val bytes = apk()
        handler = { _, _ -> MiniResponse(200, bytes) }
        val dest = File(tempDir, "update-23.apk")
        dest.writeBytes(ByteArray(50_000) { 9 }) // 旧的半截/脏数据
        val size = api.download(baseUrl(), "/v1/app/download/23", dest, bytes.size.toLong()) { _, _ -> }.getOrThrow()
        assertEquals(bytes.size.toLong(), size)
        assertArrayEquals(bytes, dest.readBytes())
    }

    @Test
    fun `下载中途断开保留部分文件 重试可续传并得到完整包`() = runBlocking {
        val bytes = apk()
        val calls = AtomicInteger(0)
        val rangeOnRetry = AtomicReference<String?>(null)
        handler = { _, headers ->
            if (calls.incrementAndGet() == 1) {
                // 声明完整长度但只写一半后直接关闭连接
                MiniResponse(200, bytes, contentLength = bytes.size, sendBytes = 100_000)
            } else {
                val range = headers["range"]
                rangeOnRetry.set(range)
                val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                val rest = bytes.copyOfRange(start, bytes.size)
                if (start > 0) {
                    MiniResponse(
                        206, rest, headers = mapOf("Content-Range" to "bytes $start-${bytes.size - 1}/${bytes.size}")
                    )
                } else MiniResponse(200, bytes)
            }
        }
        val dest = File(tempDir, "update-23.apk")
        val first = api.download(baseUrl(), "/v1/app/download/23", dest, bytes.size.toLong()) { _, _ -> }
        assertTrue("首次下载应失败或长度不足", first.isFailure || (first.getOrNull() ?: 0L) < bytes.size)
        val partial = dest.length()
        assertTrue("保留已下载的部分文件供续传: $partial", partial in 1 until bytes.size)

        val second = api.download(baseUrl(), "/v1/app/download/23", dest, bytes.size.toLong()) { _, _ -> }
        assertEquals(bytes.size.toLong(), second.getOrThrow())
        assertEquals("bytes=$partial-", rangeOnRetry.get())
        assertArrayEquals(bytes, dest.readBytes())
    }

    @Test
    fun `下载内容被篡改时 SHA-256 不一致 调用方据此拒绝安装`() = runBlocking {
        val good = apk()
        val tampered = good.copyOf().also { it[1000] = (it[1000] + 1).toByte() }
        handler = { _, _ -> MiniResponse(200, tampered) }
        val dest = File(tempDir, "update-23.apk")
        api.download(baseUrl(), "/v1/app/download/23", dest, tampered.size.toLong()) { _, _ -> }.getOrThrow()
        val expected = AppUpdatePolicy.sha256Hex(good)
        val actual = AppUpdatePolicy.sha256Hex(dest)
        assertTrue(expected != actual)
    }

    @Test
    fun `网络不可用时返回失败而不是抛异常崩溃`() = runBlocking {
        // 关掉服务器，连接被拒绝
        server.close()
        val result = api.latest(baseUrl())
        assertTrue(result.isFailure)
        val dest = File(tempDir, "update-23.apk")
        val dl = api.download(baseUrl(), "/v1/app/download/23", dest, 1000) { _, _ -> }
        assertTrue(dl.isFailure)
    }
}
