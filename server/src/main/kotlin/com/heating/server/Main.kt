package com.heating.server

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import java.util.UUID

private val log = LoggerFactory.getLogger("server")

private lateinit var db: Db
private var adminToken: String = ""

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    val dbPath = System.getenv("DB_PATH") ?: "./data/sync.db"
    adminToken = System.getenv("ADMIN_TOKEN")?.takeIf { it.isNotBlank() }
        ?: UUID.randomUUID().toString().take(12)

    java.io.File(dbPath).parentFile?.mkdirs()
    db = Db(dbPath)

    log.info("========================================")
    log.info("工单助手同步服务启动")
    log.info("数据库: {}", dbPath)
    log.info("serverId: {}", db.serverId())
    log.info("管理密码(ADMIN_TOKEN): {}", adminToken)
    log.info("管理页: http://<host>:{}/admin?token={}", port, adminToken)
    log.info("========================================")

    embeddedServer(Netty, port = port, host = "0.0.0.0") {
        module()
    }.start(wait = true)
}

fun Application.module() {
    install(ContentNegotiation) {
        json(Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = false
        })
    }
    install(CallLogging)
    install(StatusPages) {
        exception<io.ktor.server.plugins.BadRequestException> { call, cause ->
            call.respond(HttpStatusCode.BadRequest, ErrorResponse(cause.message ?: "请求格式不正确"))
        }
        exception<Throwable> { call, cause ->
            log.error("请求异常", cause)
            call.respond(HttpStatusCode.InternalServerError, ErrorResponse(cause.message ?: "internal error"))
        }
    }

    // 每日导出 JSON 备份（Q19）
    val exportDir = System.getenv("EXPORT_DIR") ?: "${System.getenv("DB_PATH") ?: "./data/sync.db"}"
        .substringBeforeLast('/').ifBlank { "./data" }
    launch {
        while (true) {
            runCatching { exportDaily(exportDir) }
                .onFailure { log.warn("每日导出失败", it) }
            kotlinx.coroutines.delay(24L * 60 * 60 * 1000)
        }
    }

    routing {

        // ---------------- 首页 ----------------
        get("/") {
            call.respondText(landingPage(db.serverId(), db.currentSeq()), ContentType.Text.Html)
        }

        // ---------------- 健康检查 ----------------
        get("/v1/health") {
            call.respond(
                HealthResponse(
                    serverId = db.serverId(),
                    version = "1.2.0",
                    seq = db.currentSeq()
                )
            )
        }

        // ---------------- 配对 ----------------
        post("/v1/pair") {
            val request = call.receive<PairRequest>()
            val response = db.consumePairCode(request.code, request.deviceId, request.deviceName)
            if (response == null) {
                call.respond(HttpStatusCode.BadRequest, ErrorResponse("配对码无效或已过期"))
            } else {
                log.info("设备配对成功 account={} device={}", response.accountName, request.deviceName)
                call.respond(response)
            }
        }

        // ---------------- 拉取增量 ----------------
        get("/v1/changes") {
            val accountId = call.accountOrNull()
                ?: return@get call.respond(HttpStatusCode.Unauthorized, ErrorResponse("未授权"))
            val since = call.request.queryParameters["since"]?.toLongOrNull() ?: 0L
            val limit = (call.request.queryParameters["limit"]?.toIntOrNull() ?: 500)
                .coerceIn(1, 1000)
            log.debug("changes account={} since={} limit={}", accountId, since, limit)
            call.respond(db.changes(since, limit))
        }

        // ---------------- 推送 ----------------
        post("/v1/push") {
            call.accountOrNull()
                ?: return@post call.respond(HttpStatusCode.Unauthorized, ErrorResponse("未授权"))
            val request = call.receive<PushRequest>()
            val response = db.push(request, request.deviceId)
            val applied = response.results.count { it.status == "applied" }
            val conflicts = response.results.count { it.status == "conflict" }
            if (applied > 0 || conflicts > 0) {
                log.info("push device={} ops={} applied={} conflict={}", request.deviceId, request.ops.size, applied, conflicts)
            }
            call.respond(response)
        }

        // ---------------- 管理页 ----------------
        get("/admin") {
            val provided = call.request.queryParameters["token"]
            if (provided.isNullOrBlank()) {
                return@get call.respondText(loginPage(error = null), ContentType.Text.Html)
            }
            if (provided != adminToken) {
                return@get call.respondText(
                    loginPage(error = "口令不正确"),
                    ContentType.Text.Html,
                    HttpStatusCode.Unauthorized
                )
            }
            val accounts = db.listAccounts()
            call.respondText(adminPage(accounts), ContentType.Text.Html)
        }

        post("/admin/accounts") {
            if (call.request.queryParameters["token"] != adminToken) {
                return@post call.respondText("unauthorized", status = HttpStatusCode.Unauthorized)
            }
            val name = call.request.queryParameters["name"]?.trim().orEmpty()
            if (name.isBlank()) return@post call.respondText("name required", status = HttpStatusCode.BadRequest)
            db.createAccount(name)
            call.respondText(adminPage(db.listAccounts()), ContentType.Text.Html)
        }

        post("/admin/paircode") {
            if (call.request.queryParameters["token"] != adminToken) {
                return@post call.respondText("unauthorized", status = HttpStatusCode.Unauthorized)
            }
            val accountId = call.request.queryParameters["accountId"].orEmpty()
            val code = db.createPairCode(accountId)
                ?: return@post call.respondText("account not found", status = HttpStatusCode.BadRequest)
            val html = """
                <html><head><meta charset="utf-8"><title>配对码</title>
                <meta name="viewport" content="width=device-width,initial-scale=1"></head>
                <body style="font-family:sans-serif;text-align:center;padding:24px">
                <h2>配对码</h2>
                <div style="font-size:48px;letter-spacing:8px;font-weight:bold">${code.code}</div>
                <p>5 分钟内有效，仅可使用一次</p>
                <img src="/admin/qr?code=${code.code}&token=$adminToken" width="240" height="240" alt="QR">
                <p>手机扫码或手输地址 + 配对码</p>
                <p><a href="/admin?token=$adminToken">返回</a></p>
                </body></html>
            """.trimIndent()
            call.respondText(html, ContentType.Text.Html)
        }

        // 二维码图片（内容：地址 + 配对码，App 端解析）
        get("/admin/qr") {
            if (call.request.queryParameters["token"] != adminToken) {
                return@get call.respondText("unauthorized", status = HttpStatusCode.Unauthorized)
            }
            val code = call.request.queryParameters["code"].orEmpty()
            val png = qrPng(code)
            call.respondBytes(png, ContentType.Image.PNG)
        }
    }
}

private suspend fun io.ktor.server.application.ApplicationCall.accountOrNull(): String? {
    val header = request.headers["Authorization"]?.trim().orEmpty()
    if (!header.startsWith("Bearer ")) return null
    val token = header.removePrefix("Bearer ").trim()
    if (token.isEmpty()) return null
    return db.accountByToken(token)
}

private fun adminPage(accounts: List<AccountResponse>): String {
    val rows = if (accounts.isEmpty()) {
        "<tr><td colspan=3>还没有账号</td></tr>"
    } else {
        accounts.joinToString("") { a ->
            """
            <tr>
              <td>${a.name}</td>
              <td>${a.id.take(8)}</td>
              <td>
                <form method="post" action="/admin/paircode?token=$adminToken&accountId=${a.id}" style="display:inline">
                  <button type="submit">生成配对码</button>
                </form>
              </td>
            </tr>
            """.trimIndent()
        }
    }
    return """
        <html><head><meta charset="utf-8"><title>工单助手 · 同步管理</title>
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <style>body{font-family:sans-serif;padding:24px}table{border-collapse:collapse}td,th{border:1px solid #ddd;padding:8px 12px}</style>
        </head><body>
        <h2>工单助手 · 同步管理</h2>
        <p>serverId: ${db.serverId()} · 当前版本序列: ${db.currentSeq()}</p>
        <form method="post" action="/admin/accounts?token=$adminToken">
          <input name="name" placeholder="账号名（如：操作人A）" required>
          <button type="submit">新增账号</button>
        </form>
        <h3>账号列表</h3>
        <table><tr><th>账号</th><th>ID</th><th>操作</th></tr>$rows</table>
        <p style="color:#888">配对新设备：生成配对码 → 手机输入 NAS 地址 + 6 位配对码（或扫码）</p>
        </body></html>
    """.trimIndent()
}

private fun qrPng(text: String): ByteArray {    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 480, 480)
    val image = BufferedImage(matrix.width, matrix.height, BufferedImage.TYPE_INT_RGB)
    for (x in 0 until matrix.width) {
        for (y in 0 until matrix.height) {
            image.setRGB(x, y, if (matrix.get(x, y)) 0x000000 else 0xFFFFFF)
        }
    }
    val out = ByteArrayOutputStream()
    ImageIO.write(image, "png", out)
    return out.toByteArray()
}

/** 把当前全量数据导出成 JSON，文件名带日期；保留最近 30 份 */
private fun exportDaily(dir: String) {
    val target = java.io.File(dir)
    target.mkdirs()
    val all = db.changes(0, 1_000_000)
    val doc = ExportDocument(
        exportedAt = System.currentTimeMillis(),
        serverId = db.serverId(),
        tickets = all.tickets,
        history = all.history,
        communities = all.communities
    )
    val json = Json { encodeDefaults = true }.encodeToString(ExportDocument.serializer(), doc)
    val stamp = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.CHINA)
        .format(java.util.Date())
    java.io.File(target, "export-$stamp.json").writeText(json)

    target.listFiles { f -> f.name.startsWith("export-") && f.name.endsWith(".json") }
        ?.sortedByDescending { it.name }
        ?.drop(30)
        ?.forEach { it.delete() }
    log.info("每日导出完成: {} 条工单", doc.tickets.size)
}

private fun landingPage(serverId: String, seq: Long): String = """
    <html><head><meta charset="utf-8"><title>工单助手 · 同步服务</title>
    <meta name="viewport" content="width=device-width,initial-scale=1">
    <style>
      body{font-family:sans-serif;max-width:640px;margin:48px auto;padding:0 20px;line-height:1.6}
      .ok{color:#2e7d32;font-weight:bold}
      code{background:#f3f3f3;padding:2px 6px;border-radius:4px}
      input,button{font-size:16px;padding:8px 10px;border-radius:6px;border:1px solid #ccc}
    </style></head><body>
    <h2>工单助手 · 同步服务</h2>
    <p class="ok">● 服务正在运行</p>
    <p>serverId：<code>$serverId</code><br>当前序列：<code>$seq</code></p>
    <h3>管理入口</h3>
    <p>输入管理口令（服务端 <code>ADMIN_TOKEN</code>）进入管理页，可创建账号、生成 6 位配对码与二维码。</p>
    <form method="get" action="/admin">
      <input name="token" placeholder="管理口令" size="28" required>
      <button type="submit">进入管理页</button>
    </form>
    <hr>
    <p style="color:#888;font-size:13px">
      接口：<code>/v1/health</code> <code>/v1/pair</code> <code>/v1/changes</code> <code>/v1/push</code><br>
      手机端在「设置 → 同步设置」填本机地址 + 配对码即可。
    </p>
    </body></html>
""".trimIndent()

private fun loginPage(error: String?): String = """
    <html><head><meta charset="utf-8"><title>管理登录</title>
    <meta name="viewport" content="width=device-width,initial-scale=1">
    <style>body{font-family:sans-serif;max-width:520px;margin:64px auto;padding:0 20px}
    input,button{font-size:16px;padding:8px 10px;border-radius:6px;border:1px solid #ccc}</style>
    </head><body>
    <h2>工单助手 · 管理登录</h2>
    ${if (error != null) "<p style='color:#c62828'>$error</p>" else ""}
    <form method="get" action="/admin">
      <input name="token" placeholder="管理口令（ADMIN_TOKEN）" size="28" required>
      <button type="submit">进入</button>
    </form>
    <p style="color:#888;font-size:13px">口令在 NAS 的 ~/heating-sync/.env 里</p>
    </body></html>
""".trimIndent()