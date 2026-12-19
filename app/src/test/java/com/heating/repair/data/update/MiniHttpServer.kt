package com.heating.repair.data.update

import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList

/** 单测用极简 HTTP/1.1 服务（仅 GET，localhost，无第三方依赖） */
class MiniHttpServer(
    private val handler: (path: String, headers: Map<String, String>) -> MiniResponse
) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = socket.localPort
    val requests = CopyOnWriteArrayList<Pair<String, Map<String, String>>>()

    @Volatile
    private var running = true
    private val acceptor = Thread {
        while (running) {
            try {
                val client = socket.accept()
                Thread { handle(client) }.apply { isDaemon = true }.start()
            } catch (_: Exception) {
                if (running) { /* ignore */ }
            }
        }
    }.apply { isDaemon = true; start() }

    private fun handle(client: Socket) {
        client.use { s ->
            val input = s.getInputStream()
            val requestLine = readLine(input) ?: return
            val headers = linkedMapOf<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val i = line.indexOf(':')
                if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
            }
            val path = requestLine.split(' ').getOrNull(1).orEmpty()
            requests += path to headers
            val response = handler(path, headers)
            val out = s.getOutputStream()
            val statusText = when (response.code) {
                200 -> "OK"; 206 -> "Partial Content"; 404 -> "Not Found"; else -> "Error"
            }
            val head = buildString {
                append("HTTP/1.1 ${response.code} $statusText\r\n")
                append("Content-Type: ${response.contentType}\r\n")
                append("Content-Length: ${response.contentLength ?: response.body.size}\r\n")
                append("Connection: close\r\n")
                response.headers.forEach { (k, v) -> append("$k: $v\r\n") }
                append("\r\n")
            }
            out.write(head.toByteArray(Charsets.ISO_8859_1))
            val writeLen = response.sendBytes?.coerceAtMost(response.body.size) ?: response.body.size
            out.write(response.body, 0, writeLen)
            out.flush()
        }
    }

    private fun readLine(input: InputStream): String? {
        val buffer = StringBuilder()
        while (true) {
            val b = input.read()
            if (b == -1) return if (buffer.isEmpty()) null else buffer.toString()
            if (b == '\n'.code) return buffer.toString().trimEnd('\r')
            buffer.append(b.toChar())
        }
    }

    override fun close() {
        running = false
        runCatching { socket.close() }
    }
}

data class MiniResponse(
    val code: Int = 200,
    val body: ByteArray,
    val contentType: String = "application/json",
    val headers: Map<String, String> = emptyMap(),
    /** 覆盖声明的 Content-Length（模拟中途断开） */
    val contentLength: Int? = null,
    /** 实际只写多少字节 */
    val sendBytes: Int? = null
)
