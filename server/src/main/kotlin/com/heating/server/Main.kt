package com.heating.server

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCall
import io.ktor.server.application.install
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.plugins.calllogging.CallLogging
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.plugins.origin
import io.ktor.server.plugins.statuspages.StatusPages
import io.ktor.server.request.receive
import io.ktor.server.request.receiveParameters
import io.ktor.server.request.receiveMultipart
import io.ktor.http.content.PartData
import io.ktor.utils.io.jvm.javaio.toInputStream
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

private val log = LoggerFactory.getLogger("server")

private lateinit var db: Db
private lateinit var adminAuth: AdminAuth

/** 初始管理口令（来自环境变量）；在后台改过密码后以数据库里的为准 */
private var bootstrapAdminToken: String = ""
/** 绑定审批开关：默认开启；应急回滚可设 BIND_APPROVAL=false 退回旧流程 */
private var bindApprovalEnabled: Boolean = true
/** 后台 Cookie 是否加 Secure；正式 NAS 部署显式设 ADMIN_COOKIE_SECURE=true */
private var adminCookieSecure: Boolean = false
/** APK 存放目录（随 /data 数据卷持久化） */
private lateinit var apkDir: File
/** 单个 APK 上限 150MB */
private const val MAX_APK_BYTES = 150L * 1024 * 1024

private val SECURITY_HEADERS = listOf(
    "Content-Security-Policy" to
        "default-src 'none'; style-src 'unsafe-inline'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'",
    "X-Content-Type-Options" to "nosniff",
    "Referrer-Policy" to "no-referrer",
    "X-Frame-Options" to "DENY",
    "Cache-Control" to "no-store"
)

fun main() {
    val port = System.getenv("PORT")?.toIntOrNull() ?: 8080
    val dbPath = System.getenv("DB_PATH") ?: "./data/sync.db"
    val dataDir = dbPath.substringBeforeLast('/', "./data").ifBlank { "." }
    apkDir = File(System.getenv("APK_DIR") ?: "$dataDir/apk").apply { mkdirs() }
    bootstrapAdminToken = System.getenv("ADMIN_TOKEN")?.takeIf { it.isNotBlank() }
        ?: UUID.randomUUID().toString().take(12)
    bindApprovalEnabled = !System.getenv("BIND_APPROVAL").orEmpty().trim().equals("false", ignoreCase = true)
    adminCookieSecure = System.getenv("ADMIN_COOKIE_SECURE").orEmpty().trim().equals("true", ignoreCase = true)
    adminAuth = AdminAuth(secureCookie = adminCookieSecure)

    java.io.File(dbPath).parentFile?.mkdirs()
    db = Db(dbPath)

    log.info("========================================")
    log.info("工单助手同步服务启动")
    log.info("数据库: {}", dbPath)
    log.info("serverId: {}", db.serverId())
    log.info("设备绑定审批: {}", if (bindApprovalEnabled) "开启" else "关闭（旧流程）")
    log.info("后台 Cookie Secure: {}", adminCookieSecure)
    log.info("更新包目录: {}", apkDir.absolutePath)
    log.info("管理页: /admin （凭口令登录）")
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
            call.respond(HttpStatusCode.InternalServerError, ErrorResponse("internal error"))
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
            call.respondHtml(landingPage(db.serverId(), db.currentSeq()))
        }

        // ---------------- 健康检查 ----------------
        get("/v1/health") {
            call.respond(HealthResponse(serverId = db.serverId(), version = "1.6.0", seq = db.currentSeq()))
        }

        // ---------------- App 更新中心（公开读取 / 仅管理员可写） ----------------
        get("/v1/app/latest") {
            call.noStore()
            val rel = db.publishedAppRelease()
                ?: return@get call.respond(HttpStatusCode.NotFound, ErrorResponse("暂无已发布版本"))
            call.respond(
                AppLatestResponse(
                    versionCode = rel.versionCode,
                    versionName = rel.versionName,
                    notes = rel.notes,
                    mandatory = rel.mandatory,
                    size = rel.size,
                    sha256 = rel.sha256,
                    publishedAt = rel.publishedAt ?: rel.uploadedAt,
                    downloadPath = "/v1/app/download/${rel.versionCode}"
                )
            )
        }

        get("/v1/app/download/{code}") {
            call.noStore()
            val code = call.parameters["code"]?.toIntOrNull()
                ?: return@get call.respond(HttpStatusCode.NotFound, ErrorResponse("版本不存在"))
            val rel = db.appRelease(code)
            if (rel == null || rel.status != "published") {
                return@get call.respond(HttpStatusCode.NotFound, ErrorResponse("版本不存在或已撤回"))
            }
            val file = File(apkDir, File(rel.fileName).name)
            if (!file.isFile) return@get call.respond(HttpStatusCode.NotFound, ErrorResponse("安装包不存在"))
            val total = file.length()
            val rangeHeader = call.request.headers["Range"]
            call.response.headers.append("Accept-Ranges", "bytes")
            call.response.headers.append("Content-Disposition", "attachment; filename=\"heating-repair-${code}.apk\"")
            val contentType = ContentType("application", "vnd.android.package-archive")
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                val spec = rangeHeader.removePrefix("bytes=").trim()
                val from = spec.substringBefore('-').toLongOrNull()
                val to = spec.substringAfter('-', "").toLongOrNull()
                if (from == null || from < 0 || from >= total || (to != null && to < from)) {
                    call.response.headers.append("Content-Range", "bytes */$total")
                    return@get call.respond(HttpStatusCode.RequestedRangeNotSatisfiable, ErrorResponse("Range 不合法"))
                }
                val end = (to ?: (total - 1)).coerceAtMost(total - 1)
                val length = (end - from + 1).toInt()
                val bytes = ByteArray(length)
                java.io.RandomAccessFile(file, "r").use { raf ->
                    raf.seek(from)
                    raf.readFully(bytes)
                }
                call.response.headers.append("Content-Range", "bytes $from-$end/$total")
                call.respondBytes(bytes, contentType, HttpStatusCode.PartialContent)
            } else {
                call.respondBytes(file.readBytes(), contentType, HttpStatusCode.OK)
            }
        }

        // ---------------- 绑定操作人（审批模式 / 旧流程兼容） ----------------
        post("/v1/bind") {
            val request = runCatching { call.receive<BindRequest>() }.getOrElse {
                return@post call.respond(HttpStatusCode.BadRequest, ErrorResponse("请求格式不正确"))
            }
            val operatorName = request.operatorName.trim()
            if (operatorName.isEmpty() || operatorName.length > 40) {
                return@post call.respond(HttpStatusCode.BadRequest, ErrorResponse("操作人姓名需为 1~40 个字符"))
            }
            if (request.deviceId.isBlank() || request.deviceId.length > 128) {
                return@post call.respond(HttpStatusCode.BadRequest, ErrorResponse("设备标识不合法"))
            }
            if (request.deviceName.length > 80) {
                return@post call.respond(HttpStatusCode.BadRequest, ErrorResponse("设备名称过长"))
            }
            val normalized = request.copy(operatorName = operatorName)
            if (!bindApprovalEnabled) {
                val response = db.bind(normalized)
                log.info("设备绑定成功（旧流程）")
                return@post call.respond(response)
            }
            when (val outcome = db.submitBind(normalized)) {
                is BindOutcome.Approved -> {
                    // 只记录结果，不打印操作人、设备名、密钥
                    log.info("设备取得已批准的绑定")
                    call.respond(outcome.response)
                }
                BindOutcome.Pending -> {
                    call.respond(HttpStatusCode.Accepted, BindPendingResponse())
                }
                BindOutcome.Rejected -> {
                    call.respond(HttpStatusCode.Forbidden, ErrorResponse("绑定申请已被管理员拒绝，如需重新申请请点击「重新申请」"))
                }
                BindOutcome.Conflict -> {
                    call.respond(HttpStatusCode.Conflict, ErrorResponse("该设备已有其他绑定申请，请联系管理员"))
                }
                BindOutcome.NeedsKey -> {
                    call.respond(HttpStatusCode.BadRequest, ErrorResponse("缺少有效的申请密钥，请升级 App 后重试"))
                }
            }
        }

        // ---------------- 拉取增量 ----------------
        get("/v1/changes") {
            call.operatorOrNull()
                ?: return@get call.respond(HttpStatusCode.Unauthorized, ErrorResponse("未授权"))
            val since = call.request.queryParameters["since"]?.toLongOrNull() ?: 0L
            val limit = (call.request.queryParameters["limit"]?.toIntOrNull() ?: 500).coerceIn(1, 1000)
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
                log.info("push ops={} applied={} conflict={}", request.ops.size, applied, conflicts)
            }
            ChangeBus.publish(response.nextSeq)
            call.respond(response)
        }

        // ---------------- 单张工单状态 ----------------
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
            if (!ChangeBus.permits.tryAcquire()) {
                // 过载时返回调用方传入的 since（视为暂无变更），客户端自行退避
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

        // ---------------- 后台：登录页 / 控制台 ----------------
        get("/admin") {
            val session = currentSession(call)
            if (session == null) {
                call.respondHtml(loginPage(null))
                return@get
            }
            call.respondAdmin(session, call.request.queryParameters["msg"])
        }

        post("/admin/login") {
            val ip = call.request.origin.remoteAddress
            adminAuth.lockRemaining(ip)?.let { remain ->
                call.response.headers.append("Retry-After", ((remain + 999) / 1000).toString())
                call.respondHtml(loginPage("登录尝试过多，请稍后再试"), HttpStatusCode.TooManyRequests)
                return@post
            }
            val params = call.receiveParameters()
            val password = params["password"].orEmpty()
            if (password.isNotEmpty() && verifyAdminPassword(password)) {
                adminAuth.recordSuccess(ip)
                val (id, _) = adminAuth.newSession()
                call.response.headers.append("Set-Cookie", sessionCookie(id, AdminAuth.SESSION_TTL_SECONDS))
                call.respondRedirect("/admin")
            } else {
                adminAuth.recordFailure(ip)
                call.respondHtml(loginPage("口令不正确"), HttpStatusCode.Unauthorized)
            }
        }

        post("/admin/logout") {
            val session = currentSession(call)
                ?: return@post call.respondRedirect("/admin")
            val params = call.receiveParameters()
            if (!csrfMatches(session, params["csrf"])) {
                call.respondHtml(loginPage("会话校验失败，请重新登录"), HttpStatusCode.Forbidden)
                return@post
            }
            adminAuth.destroy(sessionId(call))
            call.response.headers.append("Set-Cookie", clearedSessionCookie())
            call.respondRedirect("/admin?msg=logout")
        }

        post("/admin/unbind") {
            val session = currentSession(call)
                ?: return@post call.respondRedirect("/admin")
            val params = call.receiveParameters()
            if (!csrfMatches(session, params["csrf"])) {
                call.respondHtml(forbiddenPage(), HttpStatusCode.Forbidden)
                return@post
            }
            val deviceId = params["deviceId"].orEmpty()
            if (deviceId.isNotBlank()) db.unbindDevice(deviceId)
            call.respondRedirect("/admin?msg=unbound")
        }

        post("/admin/password") {
            val session = currentSession(call)
                ?: return@post call.respondRedirect("/admin")
            val params = call.receiveParameters()
            if (!csrfMatches(session, params["csrf"])) {
                call.respondHtml(forbiddenPage(), HttpStatusCode.Forbidden)
                return@post
            }
            val newPassword = params["newPassword"].orEmpty()
            if (newPassword.length < 8 || newPassword.length > 128) {
                call.respondRedirect("/admin?msg=short")
                return@post
            }
            db.setAdminPasswordHash(PasswordHasher.hash(newPassword))
            adminAuth.destroyAll()
            call.response.headers.append("Set-Cookie", clearedSessionCookie())
            call.respondRedirect("/admin?msg=changed")
        }

        post("/admin/bind/approve") {
            val session = currentSession(call)
                ?: return@post call.respondRedirect("/admin")
            val params = call.receiveParameters()
            if (!csrfMatches(session, params["csrf"])) {
                call.respondHtml(forbiddenPage(), HttpStatusCode.Forbidden)
                return@post
            }
            val deviceId = params["deviceId"].orEmpty()
            val ok = deviceId.isNotBlank() && db.approveBind(deviceId)
            call.respondRedirect("/admin?msg=" + if (ok) "approved" else "bind_gone")
        }

        post("/admin/bind/reject") {
            val session = currentSession(call)
                ?: return@post call.respondRedirect("/admin")
            val params = call.receiveParameters()
            if (!csrfMatches(session, params["csrf"])) {
                call.respondHtml(forbiddenPage(), HttpStatusCode.Forbidden)
                return@post
            }
            val deviceId = params["deviceId"].orEmpty()
            val ok = deviceId.isNotBlank() && db.rejectBind(deviceId)
            call.respondRedirect("/admin?msg=" + if (ok) "rejected" else "bind_gone")
        }

        // ---------------- 后台：App 更新管理（均需 Cookie 会话 + CSRF） ----------------
        post("/admin/app/upload") {
            val session = currentSession(call) ?: return@post call.respondRedirect("/admin")
            val fields = mutableMapOf<String, String>()
            var tempFile: File? = null
            var sha = ""
            var size = 0L
            var uploadError: String? = null
            try {
                val multipartData = call.receiveMultipart()
                while (true) {
                    val part = multipartData.readPart() ?: break
                    try {
                        when (part) {
                            is PartData.FormItem -> fields[part.name ?: ""] = part.value
                            is PartData.FileItem -> {
                                if (part.name == "apk" && tempFile == null && uploadError == null) {
                                    val tmp = File(apkDir, ".upload-${UUID.randomUUID()}.tmp")
                                    val digest = MessageDigest.getInstance("SHA-256")
                                    var tooBig = false
                                    FileOutputStream(tmp).use { out ->
                                        part.provider().toInputStream().use { input ->
                                            val buf = ByteArray(64 * 1024)
                                            while (true) {
                                                val n = input.read(buf)
                                                if (n < 0) break
                                                size += n
                                                if (size > MAX_APK_BYTES) { tooBig = true; break }
                                                digest.update(buf, 0, n)
                                                out.write(buf, 0, n)
                                            }
                                        }
                                    }
                                    when {
                                        tooBig -> { tmp.delete(); uploadError = "APK 超过 150MB 上限" }
                                        size == 0L -> { tmp.delete(); uploadError = "APK 文件为空" }
                                        else -> {
                                            tempFile = tmp
                                            sha = digest.digest().joinToString("") { "%02x".format(it) }
                                        }
                                    }
                                }
                            }
                            else -> {}
                        }
                    } finally {
                        part.dispose()
                    }
                }
            } catch (e: Exception) {
                tempFile?.delete()
                log.warn("APK 上传读取失败: {}", e.javaClass.simpleName)
                return@post call.respondHtml(errorPage("上传失败：文件读取错误"), HttpStatusCode.BadRequest)
            }
            if (!csrfMatches(session, fields["csrf"])) {
                tempFile?.delete()
                return@post call.respondHtml(forbiddenPage(), HttpStatusCode.Forbidden)
            }
            val file = tempFile
            if (uploadError != null || file == null) {
                file?.delete()
                return@post call.respondHtml(errorPage(uploadError ?: "没有收到 APK 文件"), HttpStatusCode.BadRequest)
            }
            val versionCode = fields["versionCode"]?.trim()?.toIntOrNull()
            val versionName = fields["versionName"]?.trim().orEmpty()
            val notes = fields["notes"].orEmpty().trim()
            val mandatory = fields["mandatory"] == "1" || fields["mandatory"] == "true"
            val maxCode = db.maxAppVersionCode()
            val problem = when {
                versionCode == null || versionCode <= 0 -> "versionCode 不合法"
                versionCode <= maxCode -> "versionCode 必须大于已上传/已发布的最大版本（$maxCode），不能覆盖已有包"
                versionName.isEmpty() || versionName.length > 40 -> "版本名称不能为空且不超过 40 字"
                notes.length > 4000 -> "更新说明过长（最多 4000 字）"
                else -> null
            }
            if (problem != null) {
                file.delete()
                return@post call.respondHtml(errorPage(problem), HttpStatusCode.BadRequest)
            }
            val code = versionCode!!
            val fileName = "app-$code-${sha.take(12)}.apk"
            val target = File(apkDir, fileName)
            if (target.exists() || db.appRelease(code) != null) {
                file.delete()
                return@post call.respondHtml(errorPage("该版本已存在，不能覆盖"), HttpStatusCode.Conflict)
            }
            if (!file.renameTo(target)) {
                file.delete()
                return@post call.respondHtml(errorPage("保存 APK 失败"), HttpStatusCode.InternalServerError)
            }
            val inserted = runCatching {
                db.insertAppRelease(code, versionName, notes, fileName, sha, size, mandatory, System.currentTimeMillis())
            }.getOrElse {
                target.delete()
                log.warn("保存版本信息失败: {}", it.javaClass.simpleName)
                false
            }
            if (!inserted) {
                return@post call.respondHtml(errorPage("该版本已存在，不能覆盖"), HttpStatusCode.Conflict)
            }
            log.info("APK 上传：versionCode={} size={}", code, size)
            call.respondRedirect("/admin?msg=uploaded")
        }

        post("/admin/app/publish") {
            val session = currentSession(call) ?: return@post call.respondRedirect("/admin")
            val params = call.receiveParameters()
            if (!csrfMatches(session, params["csrf"])) {
                return@post call.respondHtml(forbiddenPage(), HttpStatusCode.Forbidden)
            }
            val code = params["versionCode"]?.toIntOrNull()
            val ok = code != null && db.publishAppRelease(code, System.currentTimeMillis())
            call.respondRedirect("/admin?msg=" + if (ok) "published" else "app_gone")
        }

        post("/admin/app/withdraw") {
            val session = currentSession(call) ?: return@post call.respondRedirect("/admin")
            val params = call.receiveParameters()
            if (!csrfMatches(session, params["csrf"])) {
                return@post call.respondHtml(forbiddenPage(), HttpStatusCode.Forbidden)
            }
            val code = params["versionCode"]?.toIntOrNull()
            val ok = code != null && db.withdrawAppRelease(code, System.currentTimeMillis())
            call.respondRedirect("/admin?msg=" + if (ok) "withdrawn" else "app_gone")
        }
    }
}

// ---------------- 鉴权 / 会话 ----------------

private suspend fun ApplicationCall.respondHtml(html: String, status: HttpStatusCode = HttpStatusCode.OK) {
    SECURITY_HEADERS.forEach { (name, value) -> response.headers.append(name, value) }
    respondText(html, ContentType.Text.Html, status)
}

private suspend fun ApplicationCall.respondAdmin(session: AdminAuth.Session, msg: String?) {
    val status = request.queryParameters["status"]?.takeIf { it.isNotBlank() }
    val keyword = request.queryParameters["q"]?.takeIf { it.isNotBlank() }
    val includeDeleted = request.queryParameters["deleted"] == "1"
    respondHtml(
        adminPage(
            operators = db.listOperators(),
            tickets = db.adminTickets(status, keyword, includeDeleted),
            counts = db.ticketCounts(),
            pending = db.pendingBinds(),
            releases = db.appReleases(),
            csrf = session.csrf,
            notice = noticeText(msg),
            statusFilter = status,
            keyword = keyword.orEmpty(),
            includeDeleted = includeDeleted
        )
    )
}

private fun ApplicationCall.noStore() {
    response.headers.append("Cache-Control", "no-store")
}

private fun sessionId(call: ApplicationCall): String? {
    val header = call.request.headers["Cookie"] ?: return null
    return header.split(';').map { it.trim() }.firstOrNull { it.startsWith(AdminAuth.COOKIE_NAME + "=") }
        ?.substringAfter('=')
        ?.takeIf { it.isNotBlank() }
}

private fun currentSession(call: ApplicationCall): AdminAuth.Session? = adminAuth.session(sessionId(call))

private fun csrfMatches(session: AdminAuth.Session, supplied: String?): Boolean =
    !supplied.isNullOrBlank() && PasswordHasher.constantTimeEquals(session.csrf, supplied)

private fun sessionCookie(id: String, maxAgeSeconds: Int): String {
    val secure = if (adminCookieSecure) "; Secure" else ""
    return "${AdminAuth.COOKIE_NAME}=$id; Path=/admin; Max-Age=$maxAgeSeconds; HttpOnly; SameSite=Strict$secure"
}

private fun clearedSessionCookie(): String = sessionCookie("", 0)

/** 校验管理口令；旧格式验证通过后就地升级为 PBKDF2。 */
private fun verifyAdminPassword(password: String): Boolean {
    val record = db.adminPasswordRecord()
    if (record == null) {
        if (bootstrapAdminToken.isEmpty()) return false
        if (!PasswordHasher.constantTimeEquals(password, bootstrapAdminToken)) return false
        runCatching { db.setAdminPasswordHash(PasswordHasher.hash(password)) }
        return true
    }
    if (!PasswordHasher.verify(password, record)) return false
    if (!PasswordHasher.isModern(record)) {
        runCatching { db.setAdminPasswordHash(PasswordHasher.hash(password)) }
    }
    return true
}

private suspend fun ApplicationCall.operatorOrNull(): OperatorDto? {
    val header = request.headers["Authorization"]?.trim().orEmpty()
    if (!header.startsWith("Bearer ")) return null
    val token = header.removePrefix("Bearer ").trim()
    if (token.isEmpty()) return null
    return db.operatorByToken(token)
}

private fun noticeText(code: String?): String? = when (code) {
    "changed" -> "管理口令已更新，请用新口令重新登录"
    "unbound" -> "设备已解绑"
    "approved" -> "已批准该绑定申请，设备稍后会拿到新授权"
    "rejected" -> "已拒绝该绑定申请"
    "short" -> "新口令至少 8 位"
    "bind_gone" -> "该申请已处理或不存在"
    "uploaded" -> "APK 已上传为草稿，确认无误后点「发布」"
    "published" -> "已发布新版本（之前的已发布版本已自动撤回）"
    "withdrawn" -> "已撤回该版本，客户端将不再收到更新提示"
    "app_gone" -> "该版本状态已变化，请刷新后台"
    "logout" -> "已退出登录"
    else -> null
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
    <p>serverId：<code>${Html.esc(serverId)}</code><br>当前序列：<code>${Html.esc(seq.toString())}</code></p>
    <h3>管理入口</h3>
    <p>输入管理口令登录后台，可审批绑定申请、查看工单与设备、解绑设备、修改管理口令。</p>
    <form method="post" action="/admin/login">
      <input type="password" name="password" placeholder="管理口令" size="28" required>
      <button type="submit">登录后台</button>
    </form>
    <hr>
    <p style="color:#888;font-size:13px">
      手机端「设置 → 同步设置」填服务地址 + <b>操作人姓名</b> 即可提交绑定申请，管理员在后台批准后生效。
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
    ${if (error != null) "<p style='color:#c62828'>${Html.esc(error)}</p>" else ""}
    <form method="post" action="/admin/login">
      <input type="password" name="password" placeholder="管理口令" size="28" required>
      <button type="submit">登录</button>
    </form>
    <p style="color:#888;font-size:13px">首次口令来自服务端环境变量 ADMIN_TOKEN；登录后可在后台修改</p>
    </body></html>
""".trimIndent()

private fun forbiddenPage(): String = """
    <html><head><meta charset="utf-8"><title>会话校验失败</title></head><body>
    <h2>会话校验失败</h2>
    <p>请返回 <a href="/admin">管理后台</a> 重新登录。</p>
    </body></html>
""".trimIndent()

private fun errorPage(message: String): String = """
    <html><head><meta charset="utf-8"><title>操作失败</title></head><body>
    <h2>操作失败</h2>
    <p>${Html.esc(message)}</p>
    <p><a href="/admin">返回管理后台</a></p>
    </body></html>
""".trimIndent()

private fun formatTime(ts: Long): String =
    if (ts <= 0) "—" else SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(ts))

private fun adminPage(
    operators: List<OperatorDto>,
    tickets: List<Db.AdminTicketRow>,
    counts: Map<String, Int>,
    pending: List<PendingBindRow>,
    releases: List<AppReleaseRow>,
    csrf: String,
    notice: String?,
    statusFilter: String?,
    keyword: String,
    includeDeleted: Boolean
): String {
    val csrfField = """<input type="hidden" name="csrf" value="${Html.esc(csrf)}">"""

    val published = releases.firstOrNull { it.status == "published" }
    val publishedText = if (published == null) "暂无已发布版本"
        else "${Html.esc(published.versionName)} (versionCode ${published.versionCode})" +
            (if (published.mandatory) " · 强制更新" else " · 普通更新") +
            " · ${formatTime(published.publishedAt ?: 0)} 发布"
    val releaseRows = if (releases.isEmpty()) {
        "<tr><td colspan=7>还没有上传过 APK</td></tr>"
    } else {
        releases.joinToString("") { r ->
            val statusLabel = when (r.status) {
                "published" -> "已发布"
                "withdrawn" -> "已撤回"
                else -> "草稿（未发布）"
            }
            val action = when (r.status) {
                "published" -> """
                    <form method="post" action="/admin/app/withdraw" style="display:inline">
                      $csrfField<input type="hidden" name="versionCode" value="${r.versionCode}">
                      <button type="submit">撤回</button>
                    </form>
                    """.trimIndent()
                else -> """
                    <form method="post" action="/admin/app/publish" style="display:inline">
                      $csrfField<input type="hidden" name="versionCode" value="${r.versionCode}">
                      <button type="submit">发布</button>
                    </form>
                    """.trimIndent()
            }
            """
            <tr>
              <td><b>${Html.esc(r.versionName)}</b><br><small>code ${r.versionCode}</small></td>
              <td>${statusLabel}<br>${if (r.mandatory) "强制更新" else "普通更新"}</td>
              <td>${"%.2f".format(java.util.Locale.ROOT, r.size / 1048576.0)} MB<br><small>${r.size} 字节</small></td>
              <td style="word-break:break-all;font-size:11px"><code>${Html.esc(r.sha256)}</code></td>
              <td><small>上传 ${formatTime(r.uploadedAt)}<br>发布 ${if (r.publishedAt != null) formatTime(r.publishedAt) else "—"}<br>撤回 ${if (r.withdrawnAt != null) formatTime(r.withdrawnAt) else "—"}</small></td>
              <td>${Html.esc(r.notes).replace("\n", "<br>")}</td>
              <td>$action</td>
            </tr>
            """.trimIndent()
        }
    }

    val pendingRows = if (pending.isEmpty()) {
        "<tr><td colspan=5>暂无待审批申请</td></tr>"
    } else {
        pending.joinToString("") { p ->
            """
            <tr>
              <td>${Html.esc(p.operatorName)}</td>
              <td>${Html.esc(p.deviceName.ifBlank { "未知设备" })}</td>
              <td><code>${Html.esc(p.deviceId.take(8))}</code></td>
              <td>${formatTime(p.createdAt)}</td>
              <td>
                <form method="post" action="/admin/bind/approve" style="display:inline">
                  $csrfField<input type="hidden" name="deviceId" value="${Html.esc(p.deviceId)}">
                  <button type="submit">批准</button>
                </form>
                <form method="post" action="/admin/bind/reject" style="display:inline">
                  $csrfField<input type="hidden" name="deviceId" value="${Html.esc(p.deviceId)}">
                  <button type="submit">拒绝</button>
                </form>
              </td>
            </tr>
            """.trimIndent()
        }
    }

    val deviceRows = if (operators.isEmpty()) {
        "<tr><td colspan=6>还没有设备绑定</td></tr>"
    } else {
        operators.joinToString("") { op ->
            val currentIds = op.devices.map { it.deviceId }.toSet()
            val historyCount = op.historicDevices.count { it.deviceId !in currentIds }
            val rowSpan = op.devices.size + historyCount
            val currentRows = if (op.devices.isEmpty()) {
                "<tr><td rowspan=${rowSpan + 1}>${Html.esc(op.name)}</td><td colspan=5>（当前无绑定设备）</td></tr>"
            } else {
                op.devices.joinToString("") { d ->
                    """
                    <tr>
                      <td rowspan=$rowSpan>${Html.esc(op.name)}</td>
                      <td>${Html.esc(d.deviceName.ifBlank { "未知设备" })}</td>
                      <td><code>${Html.esc(d.deviceId.take(8))}</code></td>
                      <td>${formatTime(d.lastSeen)}</td>
                      <td>当前</td>
                      <td>
                        <form method="post" action="/admin/unbind" style="display:inline">
                          $csrfField<input type="hidden" name="deviceId" value="${Html.esc(d.deviceId)}">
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
                  <td>${Html.esc(d.deviceName.ifBlank { "未知设备" })}</td>
                  <td><code>${Html.esc(d.deviceId.take(8))}</code></td>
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
              <td>${Html.esc(t.community)} ${Html.esc(t.building)} ${Html.esc(t.unit)} ${Html.esc(t.room)}</td>
              <td>${Html.esc(t.owner)}</td>
              <td>${Html.esc(t.phone)}${if (t.phone2.isBlank()) "" else "<br>" + Html.esc(t.phone2)}</td>
              <td>${Html.esc(t.content)}</td>
              <td style="color:$statusColor">${Html.esc(t.status)}$deletedTag</td>
              <td>${Html.esc(resultText(t))}</td>
              <td>${Html.esc(visitText(t.visitAt))}</td>
              <td>${Html.esc(t.assignee.ifBlank { "—" })}</td>
              <td>${Html.esc(row.lastOperator.ifBlank { "—" })}</td>
              <td>${formatTime(t.updatedAt)}</td>
            </tr>
            """.trimIndent()
        }
    }

    val undone = counts["未完成"] ?: 0
    val done = counts["已完成"] ?: 0
    val keywordEncoded = URLEncoder.encode(keyword, "UTF-8")
    val encodedFilter = statusFilter?.let { URLEncoder.encode(it, "UTF-8") }.orEmpty()
    fun chip(label: String, value: String): String {
        val active = (statusFilter ?: "") == value
        val style = if (active) "background:#1976d2;color:#fff;border-color:#1976d2" else ""
        return "<a href=\"/admin?status=${URLEncoder.encode(value, "UTF-8")}&q=${keywordEncoded}&deleted=${if (includeDeleted) 1 else 0}\" " +
            "style=\"padding:4px 12px;border:1px solid #ccc;border-radius:14px;text-decoration:none;$style\">${Html.esc(label)}</a>"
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
        ${if (notice != null) "<p style='color:#2e7d32'>${Html.esc(notice)}</p>" else ""}
        <p>serverId：<code>${Html.esc(db.serverId())}</code> · 当前序列：${db.currentSeq()}
          <form method="post" action="/admin/logout" style="display:inline;margin-left:12px">
            $csrfField<button type="submit">退出登录</button>
          </form>
        </p>

        <h3>待审批绑定申请（${pending.size}）</h3>
        <table>
          <tr><th>操作人</th><th>设备</th><th>机器码</th><th>提交时间</th><th>操作</th></tr>
          $pendingRows
        </table>

        <h3>工单（未完成 $undone · 已完成 $done）</h3>
        <form method="get" action="/admin" style="margin-bottom:10px">
          <input type="hidden" name="status" value="${Html.esc(statusFilter ?: "")}">
          <input name="q" value="${Html.esc(keyword)}" placeholder="搜小区 / 房号 / 业主 / 电话 / 内容" size="30">
          <button type="submit">搜索</button>
          <a href="/admin" style="margin-left:10px">重置</a>
        </form>
        <div class="chips" style="margin-bottom:12px">
          ${chip("全部", "")}
          ${chip("未完成", "未完成")}
          ${chip("已完成", "已完成")}
          <a href="/admin?status=$encodedFilter&q=$keywordEncoded&deleted=${if (includeDeleted) 0 else 1}"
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
        <form method="post" action="/admin/password">
          $csrfField
          <input type="password" name="newPassword" placeholder="新口令（至少 8 位）" required>
          <button type="submit">修改</button>
        </form>
        <p style="color:#888;font-size:13px">改完后旧口令立即失效，所有登录会话需重新登录。</p>

        <h3>App 更新中心</h3>
        <p>当前已发布：${publishedText}</p>
        <p style="color:#888;font-size:13px">手机端「设置 → 检查更新」会自动发现已发布版本；APK 下载公开只读，上传/发布/撤回仅登录管理员可操作。</p>
        <form method="post" action="/admin/app/upload" enctype="multipart/form-data" style="margin-bottom:12px">
          $csrfField
          <input type="text" name="versionName" placeholder="版本名称，如 2.0.0" maxlength="40" required>
          <input type="number" name="versionCode" placeholder="versionCode，如 22" min="1" required>
          <label><input type="checkbox" name="mandatory" value="1"> 强制更新</label>
          <div style="margin:6px 0"><textarea name="notes" rows="2" cols="80" maxlength="4000" placeholder="更新说明（会显示在手机上）"></textarea></div>
          <input type="file" name="apk" accept=".apk,application/vnd.android.package-archive" required>
          <button type="submit">上传 APK（先存为草稿）</button>
        </form>
        <table>
          <tr><th>版本</th><th>类型/状态</th><th>大小</th><th>SHA-256</th><th>时间</th><th>更新说明</th><th>操作</th></tr>
          $releaseRows
        </table>
        </body></html>
    """.trimIndent()
}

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
