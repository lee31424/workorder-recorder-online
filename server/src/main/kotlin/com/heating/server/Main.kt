package com.heating.server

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
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID

private val log = LoggerFactory.getLogger("server")

private lateinit var db: Db

/** 初始管理口令（来自环境变量）；在后台改过密码后以数据库里的为准 */
private var bootstrapAdminToken: String = ""

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    val dbPath = System.getenv("DB_PATH") ?: "./data/sync.db"
    bootstrapAdminToken = System.getenv("ADMIN_TOKEN")?.takeIf { it.isNotBlank() }
        ?: UUID.randomUUID().toString().take(12)

    java.io.File(dbPath).parentFile?.mkdirs()
    db = Db(dbPath)

    log.info("========================================")
    log.info("工单助手同步服务启动")
    log.info("数据库: {}", dbPath)
    log.info("serverId: {}", db.serverId())
    log.info("初始管理口令: {} （可在后台页面修改）", bootstrapAdminToken)
    log.info("管理页: http://<host>:{}/admin", port)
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

    val exportDir = System.getenv("EXPORT_DIR")
        ?: (System.getenv("DB_PATH") ?: "./data/sync.db").substringBeforeLast('/').ifBlank { "./data" }
    launch {
        while (true) {
            runCatching { exportDaily(exportDir) }.onFailure { log.warn("每日导出失败", it) }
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
            call.respond(HealthResponse(serverId = db.serverId(), version = "1.4.0", seq = db.currentSeq()))
        }

        // ---------------- 绑定操作人（取代配对码） ----------------
        post("/v1/bind") {
            val request = call.receive<BindRequest>()
            if (request.operatorName.isBlank()) {
                return@post call.respond(HttpStatusCode.BadRequest, ErrorResponse("操作人不能为空"))
            }
            val response = db.bind(request)
            log.info("设备绑定成功 operator={} device={} ({})",
                response.operatorName, request.deviceId.take(8), request.deviceName)
            call.respond(response)
        }

        // ---------------- 拉取增量 ----------------
        get("/v1/changes") {
            val operator = call.operatorOrNull()
                ?: return@get call.respond(HttpStatusCode.Unauthorized, ErrorResponse("未授权"))
            val since = call.request.queryParameters["since"]?.toLongOrNull() ?: 0L
            val limit = (call.request.queryParameters["limit"]?.toIntOrNull() ?: 500).coerceIn(1, 1000)
            log.debug("changes operator={} since={} limit={}", operator.name, since, limit)
            call.respond(db.changes(since, limit))
        }

        // ---------------- 推送 ----------------
        post("/v1/push") {
            call.operatorOrNull()
                ?: return@post call.respond(HttpStatusCode.Unauthorized, ErrorResponse("未授权"))
            val request = call.receive<PushRequest>()
            val response = db.push(request, request.deviceId)
            val applied = response.results.count { it.status == "applied" }
            val conflicts = response.results.count { it.status == "conflict" }
            if (applied > 0 || conflicts > 0) {
                log.info("push device={} ops={} applied={} conflict={}",
                    request.deviceId.take(8), request.ops.size, applied, conflicts)
            }
            ChangeBus.publish(response.nextSeq)
            call.respond(response)
        }

        // ---------------- 单张工单状态（打开详情前确认是否已被删除） ----------------
        get("/v1/ticket/{id}") {
            call.operatorOrNull()
                ?: return@get call.respond(HttpStatusCode.Unauthorized, ErrorResponse("未授权"))
            val id = call.parameters["id"].orEmpty()
            val (exists, deleted) = db.ticketState(id)
            call.respond(TicketStateResponse(id, exists, deleted))
        }

        // ---------------- 准实时等待（长轮询） ----------------
        get("/v1/wait") {
            call.operatorOrNull()
                ?: return@get call.respond(HttpStatusCode.Unauthorized, ErrorResponse("未授权"))
            val since = call.request.queryParameters["since"]?.toLongOrNull() ?: 0L
            val timeoutSec = (call.request.queryParameters["timeout"]?.toIntOrNull() ?: 10).coerceIn(1, 30)
            val current = db.currentSeq()
            if (current > since) {
                return@get call.respond(WaitResponse(current))
            }
            // 并发上限：拿不到许可就立刻返回，客户端会自己退避
            if (!ChangeBus.permits.tryAcquire()) {
                // 返回调用方传入的 since（视为「暂无新变更」），让客户端进入退避，
                // 避免旧版客户端把「立即返回」当成有变更而空转
                kotlinx.coroutines.delay(300)
                return@get call.respond(WaitResponse(since))
            }
            val changed = kotlinx.coroutines.withTimeoutOrNull(timeoutSec * 1000L) {
                try {
                    ChangeBus.seqFlow.first { it > since }
                } finally {
                    ChangeBus.permits.release()
                }
            }
            call.respond(WaitResponse(changed ?: db.currentSeq()))
        }

        // ---------------- 管理页 ----------------
        get("/admin") {
            val token = call.request.queryParameters["token"]
            if (token.isNullOrBlank()) {
                return@get call.respondText(loginPage(null), ContentType.Text.Html)
            }
            if (!checkAdmin(token)) {
                return@get call.respondText(
                    loginPage("口令不正确"), ContentType.Text.Html, HttpStatusCode.Unauthorized
                )
            }
            val status = call.request.queryParameters["status"]?.takeIf { it.isNotBlank() }
            val keyword = call.request.queryParameters["q"]?.takeIf { it.isNotBlank() }
            val includeDeleted = call.request.queryParameters["deleted"] == "1"
            call.respondText(
                adminPage(
                    operators = db.listOperators(),
                    tickets = db.adminTickets(status, keyword, includeDeleted),
                    counts = db.ticketCounts(),
                    token = token,
                    notice = null,
                    statusFilter = status,
                    keyword = keyword.orEmpty(),
                    includeDeleted = includeDeleted
                ),
                ContentType.Text.Html
            )
        }

        post("/admin/unbind") {
            val token = call.request.queryParameters["token"].orEmpty()
            if (!checkAdmin(token)) return@post call.respondText("unauthorized", status = HttpStatusCode.Unauthorized)
            val deviceId = call.request.queryParameters["deviceId"].orEmpty()
            db.unbindDevice(deviceId)
            call.respondRedirect("/admin?token=$token")
        }

        post("/admin/password") {
            val token = call.request.queryParameters["token"].orEmpty()
            val newPassword = call.request.queryParameters["newPassword"].orEmpty().trim()
            if (!checkAdmin(token)) return@post call.respondText("unauthorized", status = HttpStatusCode.Unauthorized)
            if (newPassword.length < 4) {
                return@post call.respondRedirect("/admin?token=$token&error=short")
            }
            val salt = UUID.randomUUID().toString().take(8)
            db.setAdminPassword(salt, hashPassword(salt, newPassword))
            log.info("管理口令已被修改")
            call.respondRedirect("/admin?token=$newPassword&changed=1")
        }
    }
}

// ---------------- 鉴权 ----------------

private fun hashPassword(salt: String, password: String): String {
    val digest = MessageDigest.getInstance("SHA-256")
    return digest.digest((salt + password).toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
}

private fun checkAdmin(token: String): Boolean {
    val record = db.adminPasswordRecord()
    return if (record == null) {
        token == bootstrapAdminToken
    } else {
        val salt = record.substringBefore(':')
        val expected = record.substringAfter(':', "")
        expected == hashPassword(salt, token)
    }
}

private suspend fun io.ktor.server.application.ApplicationCall.operatorOrNull(): OperatorDto? {
    val header = request.headers["Authorization"]?.trim().orEmpty()
    if (!header.startsWith("Bearer ")) return null
    val token = header.removePrefix("Bearer ").trim()
    if (token.isEmpty()) return null
    return db.operatorByToken(token)
}

// ---------------- 页面 ----------------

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
    <p>输入管理口令进入后台，可查看已绑定设备、解绑设备、修改管理口令。</p>
    <form method="get" action="/admin">
      <input name="token" placeholder="管理口令" size="28" required>
      <button type="submit">进入后台</button>
    </form>
    <hr>
    <p style="color:#888;font-size:13px">
      手机端「设置 → 同步设置」填服务地址 + <b>操作人姓名</b> 即可绑定，无需配对码。<br>
      接口：<code>/v1/bind</code> <code>/v1/changes</code> <code>/v1/push</code> <code>/v1/health</code>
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
      <input name="token" placeholder="管理口令" size="28" required>
      <button type="submit">进入</button>
    </form>
    <p style="color:#888;font-size:13px">首次口令来自服务端环境变量 ADMIN_TOKEN，可在后台修改</p>
    </body></html>
""".trimIndent()

private fun formatTime(ts: Long): String =
    if (ts <= 0) "—" else SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(ts))

private fun adminPage(
    operators: List<OperatorDto>,
    tickets: List<Db.AdminTicketRow>,
    counts: Map<String, Int>,
    token: String,
    notice: String?,
    statusFilter: String?,
    keyword: String,
    includeDeleted: Boolean
): String {
    val deviceRows = if (operators.isEmpty()) {
        "<tr><td colspan=6>还没有设备绑定</td></tr>"
    } else {
        operators.joinToString("") { op ->
            val currentIds = op.devices.map { it.deviceId }.toSet()
            val currentRows = if (op.devices.isEmpty()) {
                "<tr><td rowspan=2>${op.name}</td><td colspan=5>（当前无绑定设备）</td></tr>"
            } else {
                op.devices.joinToString("") { d ->
                    """
                    <tr>
                      <td rowspan=${op.devices.size + op.historicDevices.count { it.deviceId !in currentIds }.coerceAtLeast(1)}>${op.name}</td>
                      <td>${d.deviceName.ifBlank { "未知设备" }}</td>
                      <td><code>${d.deviceId.take(8)}</code></td>
                      <td>${formatTime(d.lastSeen)}</td>
                      <td>当前</td>
                      <td>
                        <form method="post" action="/admin/unbind?token=$token&deviceId=${d.deviceId}" style="display:inline">
                          <button type="submit">解绑</button>
                        </form>
                      </td>
                    </tr>
                    """.trimIndent()
                }
            }
            val historyRows = op.historicDevices.filter { it.deviceId !in currentIds }.joinToString("") { d ->
                """
                <tr>
                  <td>${d.deviceName.ifBlank { "未知设备" }}</td>
                  <td><code>${d.deviceId.take(8)}</code></td>
                  <td>${formatTime(d.lastSeen)}</td>
                  <td><span style="color:#888">历史</span></td>
                  <td></td>
                </tr>
                """.trimIndent()
            }
            currentRows + historyRows
        }
    }

    val ticketRows = if (tickets.isEmpty()) {
        "<tr><td colspan=10>没有符合条件的工单</td></tr>"
    } else {
        tickets.joinToString("") { row ->
            val t = row.ticket
            val statusColor = if (t.status.contains("完成")) "#2e7d32" else "#c62828"
            val deletedTag = if (t.deletedAt != null) " <span style='color:#999'>（已删除）</span>" else ""
            """
            <tr>
              <td>${t.community} ${t.building} ${t.unit} ${t.room}</td>
              <td>${t.owner}</td>
              <td>${t.phone}${if (t.phone2.isBlank()) "" else "<br>" + t.phone2}</td>
              <td>${escapeHtml(t.content)}</td>
              <td style="color:$statusColor">${t.status}$deletedTag</td>
              <td>${resultText(t)}</td>
              <td>${visitText(t.visitAt)}</td>
              <td>${t.assignee.ifBlank { "—" }}</td>
              <td>${row.lastOperator.ifBlank { "—" }}</td>
              <td>${formatTime(t.updatedAt)}</td>
            </tr>
            """.trimIndent()
        }
    }

    val undone = counts["未完成"] ?: 0
    val done = counts["已完成"] ?: 0
    fun chip(label: String, value: String): String {
        val active = (statusFilter ?: "") == value
        val style = if (active) "background:#1976d2;color:#fff;border-color:#1976d2" else ""
        return "<a href=\"/admin?token=$token&status=$value&q=${java.net.URLEncoder.encode(keyword, "UTF-8")}&deleted=${if (includeDeleted) 1 else 0}\" " +
            "style=\"padding:4px 12px;border:1px solid #ccc;border-radius:14px;text-decoration:none;$style\">$label</a>"
    }

    return """
        <html><head><meta charset="utf-8"><title>工单助手 · 同步后台</title>
        <meta name="viewport" content="width=device-width,initial-scale=1">
        <style>
          body{font-family:sans-serif;padding:24px;max-width:1200px;margin:0 auto}
          table{border-collapse:collapse;width:100%%;font-size:14px}td,th{border:1px solid #e2e2e2;padding:7px 10px;text-align:left;vertical-align:top}
          th{background:#f5f5f5}
          input,button{font-size:14px;padding:6px 10px;border-radius:6px;border:1px solid #ccc}
          h3{margin-top:30px}
          .chips a{margin-right:8px}
        </style></head><body>
        <h2>工单助手 · 同步后台</h2>
        ${if (notice != null) "<p style='color:#2e7d32'>$notice</p>" else ""}
        <p>serverId：<code>${db.serverId()}</code> · 当前序列：${db.currentSeq()}</p>

        <h3>工单（未完成 $undone · 已完成 $done）</h3>
        <form method="get" action="/admin" style="margin-bottom:10px">
          <input type="hidden" name="token" value="$token">
          <input type="hidden" name="status" value="${statusFilter ?: ""}">
          <input name="q" value="${escapeHtml(keyword)}" placeholder="搜小区 / 房号 / 业主 / 电话 / 内容" size="30">
          <button type="submit">搜索</button>
          <a href="/admin?token=$token" style="margin-left:10px">重置</a>
        </form>
        <div class="chips" style="margin-bottom:12px">
          ${chip("全部", "")}
          ${chip("未完成", "未完成")}
          ${chip("已完成", "已完成")}
          <a href="/admin?token=$token&status=${statusFilter ?: ""}&q=${java.net.URLEncoder.encode(keyword, "UTF-8")}&deleted=${if (includeDeleted) 0 else 1}"
             style="padding:4px 12px;border:1px solid #ccc;border-radius:14px;text-decoration:none">
            ${if (includeDeleted) "隐藏已删除" else "显示已删除"}
          </a>
        </div>
        <table>
          <tr><th>地址</th><th>业主</th><th>电话</th><th>报修内容</th><th>状态</th><th>处理结果</th><th>上门时间</th><th>维修人</th><th>最后操作人</th><th>更新时间</th></tr>
          $ticketRows
        </table>

        <h3>已绑定设备（操作人 + 机器码）</h3>
        <table>
          <tr><th>操作人</th><th>设备</th><th>机器码</th><th>最后在线</th><th>状态</th><th>操作</th></tr>
          $deviceRows
        </table>

        <h3>修改管理口令</h3>
        <form method="post" action="/admin/password?token=$token">
          <input name="newPassword" placeholder="新口令（至少 4 位）" required>
          <button type="submit">修改</button>
        </form>
        <p style="color:#888;font-size:13px">改完后旧口令立即失效，请用新口令登录。</p>
        </body></html>
    """.trimIndent()
}

private fun escapeHtml(text: String): String = text
    .replace("&", "&amp;")
    .replace("<", "&lt;")
    .replace(">", "&gt;")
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
    val stamp = SimpleDateFormat("yyyyMMdd", Locale.CHINA).format(Date())
    java.io.File(target, "export-$stamp.json").writeText(json)
    target.listFiles { f -> f.name.startsWith("export-") && f.name.endsWith(".json") }
        ?.sortedByDescending { it.name }?.drop(30)?.forEach { it.delete() }
    log.info("每日导出完成: {} 条工单", doc.tickets.size)
}

/** 后台展示：处理结果文案（自定义时优先显示手填内容） */
private fun resultText(t: TicketDto): String {
    val type = t.resultType ?: return "—"
    if (type == "CUSTOM") return t.resultNote.ifBlank { "自定义" }
    return when (type) {
        "NORMAL" -> "温度正常"
        "FILTER_BLOCKED" -> "滤网堵塞"
        "HYDRAULIC_IMBALANCE" -> "水力不平衡"
        else -> type
    }
}

/** 后台展示：上门时间（今天/明天/后天 相对换算） */
private fun visitText(visitAt: Long?): String {
    if (visitAt == null || visitAt <= 0L) return "—"
    val clock = SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(visitAt))
    val today = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    val target = Calendar.getInstance().apply {
        timeInMillis = visitAt
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    val offset = ((target.timeInMillis - today.timeInMillis) / (24L * 60 * 60 * 1000)).toInt()
    return when (offset) {
        0 -> "今天 $clock"
        1 -> "明天 $clock"
        2 -> "后天 $clock"
        else -> {
            val prefix = SimpleDateFormat("MM-dd", Locale.CHINA).format(Date(visitAt))
            if (offset < 0) "$prefix $clock（已过期）" else "$prefix $clock"
        }
    }
}
