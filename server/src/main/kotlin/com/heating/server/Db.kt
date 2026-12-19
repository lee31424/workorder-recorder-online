package com.heating.server

import java.sql.Connection
import java.sql.DriverManager
import java.util.UUID
import kotlin.random.Random

/**
 * SQLite 存储层。单文件库、WAL 模式，所有写操作串行化（synchronized）。
 */
class Db(private val path: String) {

    init {
        Class.forName("org.sqlite.JDBC")
        connect().use { c ->
            c.createStatement().use { st ->
                st.execute("PRAGMA journal_mode=WAL")
                st.execute("PRAGMA busy_timeout=5000")
                st.execute(
                    """CREATE TABLE IF NOT EXISTS meta (
                        key TEXT PRIMARY KEY,
                        value TEXT NOT NULL
                    )"""
                )
                st.execute(
                    """CREATE TABLE IF NOT EXISTS accounts (
                        id TEXT PRIMARY KEY,
                        name TEXT NOT NULL,
                        created_at INTEGER NOT NULL
                    )"""
                )
                st.execute(
                    """CREATE TABLE IF NOT EXISTS pair_codes (
                        code TEXT PRIMARY KEY,
                        account_id TEXT NOT NULL,
                        expires_at INTEGER NOT NULL,
                        used INTEGER NOT NULL DEFAULT 0
                    )"""
                )
                st.execute(
                    """CREATE TABLE IF NOT EXISTS tokens (
                        token TEXT PRIMARY KEY,
                        account_id TEXT NOT NULL,
                        device_id TEXT NOT NULL,
                        device_name TEXT NOT NULL DEFAULT '',
                        created_at INTEGER NOT NULL
                    )"""
                )
                st.execute(
                    """CREATE TABLE IF NOT EXISTS tickets (
                        id TEXT PRIMARY KEY,
                        community TEXT NOT NULL DEFAULT '',
                        building TEXT NOT NULL DEFAULT '',
                        unit TEXT NOT NULL DEFAULT '',
                        room TEXT NOT NULL DEFAULT '',
                        owner TEXT NOT NULL DEFAULT '',
                        phone TEXT NOT NULL DEFAULT '',
                        phone2 TEXT NOT NULL DEFAULT '',
                        content TEXT NOT NULL DEFAULT '',
                        status TEXT NOT NULL DEFAULT '未完成',
                        contact_note TEXT NOT NULL DEFAULT '',
                        assignee TEXT NOT NULL DEFAULT '',
                        source TEXT NOT NULL DEFAULT 'PASTE',
                        raw_text TEXT NOT NULL DEFAULT '',
                        created_at INTEGER NOT NULL,
                        updated_at INTEGER NOT NULL,
                        completed_at INTEGER,
                        visit_at INTEGER,
                        result_type TEXT,
                        result_note TEXT NOT NULL DEFAULT '',
                        deleted_at INTEGER,
                        rev INTEGER NOT NULL DEFAULT 1,
                        device_id TEXT NOT NULL,
                        sync_state TEXT NOT NULL DEFAULT 'SYNCED'
                    )"""
                )
                st.execute(
                    """CREATE TABLE IF NOT EXISTS ticket_history (
                        id TEXT PRIMARY KEY,
                        ticket_id TEXT NOT NULL,
                        action TEXT NOT NULL DEFAULT 'EDIT',
                        detail TEXT NOT NULL DEFAULT '',
                        field_name TEXT,
                        before_val TEXT,
                        after_val TEXT,
                        device_id TEXT NOT NULL DEFAULT '',
                        created_at INTEGER NOT NULL
                    )"""
                )
                st.execute("CREATE INDEX IF NOT EXISTS idx_history_ticket ON ticket_history(ticket_id, created_at)")
                st.execute(
                    """CREATE TABLE IF NOT EXISTS communities (
                        name TEXT PRIMARY KEY,
                        deleted_at INTEGER,
                        rev INTEGER NOT NULL DEFAULT 1
                    )"""
                )
                st.execute(
                    """CREATE TABLE IF NOT EXISTS change_seq (
                        id INTEGER PRIMARY KEY AUTOINCREMENT,
                        entity TEXT NOT NULL,
                        entity_id TEXT NOT NULL,
                        rev INTEGER NOT NULL,
                        origin_device TEXT NOT NULL DEFAULT '',
                        changed_at INTEGER NOT NULL
                    )"""
                )
                st.execute(
                    """CREATE TABLE IF NOT EXISTS op_log (
                        op_id TEXT PRIMARY KEY,
                        result TEXT NOT NULL,
                        created_at INTEGER NOT NULL
                    )"""
                )
                // 操作人 + 设备绑定（取代配对码）
                st.execute(
                    """CREATE TABLE IF NOT EXISTS operators (
                        id TEXT PRIMARY KEY,
                        name TEXT NOT NULL UNIQUE,
                        created_at INTEGER NOT NULL
                    )"""
                )
                st.execute(
                    """CREATE TABLE IF NOT EXISTS devices (
                        device_id TEXT PRIMARY KEY,
                        operator_id TEXT NOT NULL,
                        device_name TEXT NOT NULL DEFAULT '',
                        bound_at INTEGER NOT NULL,
                        last_seen INTEGER NOT NULL
                    )"""
                )
                // 操作人使用过的设备历史（后台展示用）
                st.execute(
                    """CREATE TABLE IF NOT EXISTS device_history (
                        operator_id TEXT NOT NULL,
                        device_id TEXT NOT NULL,
                        device_name TEXT NOT NULL DEFAULT '',
                        first_seen INTEGER NOT NULL,
                        last_seen INTEGER NOT NULL,
                        PRIMARY KEY (operator_id, device_id)
                    )"""
                )
                // 绑定申请（管理员审批）：一个设备一行；只保存申请密钥的 SHA-256，不存明文
                st.execute(
                    """CREATE TABLE IF NOT EXISTS bind_requests (
                        device_id TEXT PRIMARY KEY,
                        operator_name TEXT NOT NULL,
                        device_name TEXT NOT NULL DEFAULT '',
                        status TEXT NOT NULL DEFAULT 'pending',
                        key_hash TEXT NOT NULL,
                        token TEXT,
                        created_at INTEGER NOT NULL,
                        resolved_at INTEGER
                    )"""
                )
                // App 更新中心：发布的 APK 元数据（文件保存在 /data/apk，随数据卷持久化）
                st.execute(
                    """CREATE TABLE IF NOT EXISTS app_releases (
                        version_code INTEGER PRIMARY KEY,
                        version_name TEXT NOT NULL,
                        notes TEXT NOT NULL DEFAULT '',
                        file_name TEXT NOT NULL,
                        sha256 TEXT NOT NULL,
                        size INTEGER NOT NULL,
                        mandatory INTEGER NOT NULL DEFAULT 0,
                        status TEXT NOT NULL DEFAULT 'draft',
                        uploaded_at INTEGER NOT NULL,
                        published_at INTEGER,
                        withdrawn_at INTEGER
                    )"""
                )
                // 历史记录增加操作人列（老库自动补）
                runCatching {
                    st.execute("ALTER TABLE ticket_history ADD COLUMN operator TEXT NOT NULL DEFAULT ''")
                }
                // 工单增加上门时间 / 处理结果列（老库自动补）
                runCatching { st.execute("ALTER TABLE tickets ADD COLUMN visit_at INTEGER") }
                runCatching { st.execute("ALTER TABLE tickets ADD COLUMN result_type TEXT") }
                runCatching {
                    st.execute("ALTER TABLE tickets ADD COLUMN result_note TEXT NOT NULL DEFAULT ''")
                }
            }
        }
    }

    private fun connect(): Connection =
        DriverManager.getConnection("jdbc:sqlite:$path").also { it.autoCommit = true }

    // ---------------- meta ----------------

    fun serverId(): String = synchronized(this) {
        connect().use { c ->
            c.prepareStatement("SELECT value FROM meta WHERE key='serverId'").use { ps ->
                ps.executeQuery().use { rs ->
                    if (rs.next()) return@synchronized rs.getString(1)
                }
            }
            val id = "nas-" + UUID.randomUUID().toString().take(8)
            c.prepareStatement("INSERT INTO meta(key,value) VALUES('serverId',?)").use { ps ->
                ps.setString(1, id)
                ps.executeUpdate()
            }
            id
        }
    }

    fun currentSeq(): Long = synchronized(this) {
        connect().use { c ->
            c.createStatement().use { st ->
                st.executeQuery("SELECT COALESCE(MAX(id),0) FROM change_seq").use { rs ->
                    if (rs.next()) rs.getLong(1) else 0L
                }
            }
        }
    }

    // ---------------- 账号与配对 ----------------

    fun createAccount(name: String): AccountResponse = synchronized(this) {
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        connect().use { c ->
            c.prepareStatement("INSERT INTO accounts(id,name,created_at) VALUES(?,?,?)").use { ps ->
                ps.setString(1, id)
                ps.setString(2, name)
                ps.setLong(3, now)
                ps.executeUpdate()
            }
        }
        AccountResponse(id, name, now)
    }

    fun listAccounts(): List<AccountResponse> = synchronized(this) {
        connect().use { c ->
            c.createStatement().use { st ->
                st.executeQuery("SELECT id,name,created_at FROM accounts ORDER BY created_at").use { rs ->
                    val list = mutableListOf<AccountResponse>()
                    while (rs.next()) list += AccountResponse(rs.getString(1), rs.getString(2), rs.getLong(3))
                    list
                }
            }
        }
    }

    fun createPairCode(accountId: String): PairCodeResponse? = synchronized(this) {
        connect().use { c ->
            c.prepareStatement("SELECT 1 FROM accounts WHERE id=?").use { ps ->
                ps.setString(1, accountId)
                ps.executeQuery().use { rs -> if (!rs.next()) return@synchronized null }
            }
            var code: String
            var tries = 0
            do {
                code = (100000 + Random.nextInt(900000)).toString()
                tries++
                val exists = c.prepareStatement("SELECT 1 FROM pair_codes WHERE code=?").use { ps ->
                    ps.setString(1, code)
                    ps.executeQuery().use { rs -> rs.next() }
                }
            } while (exists && tries < 20)

            val expiresAt = System.currentTimeMillis() + 5 * 60 * 1000
            c.prepareStatement("INSERT OR REPLACE INTO pair_codes(code,account_id,expires_at,used) VALUES(?,?,?,0)").use { ps ->
                ps.setString(1, code)
                ps.setString(2, accountId)
                ps.setLong(3, expiresAt)
                ps.executeUpdate()
            }
            PairCodeResponse(code, accountId, expiresAt)
        }
    }

    fun consumePairCode(code: String, deviceId: String, deviceName: String): PairResponse? = synchronized(this) {
        connect().use { c ->
            val row = c.prepareStatement(
                "SELECT account_id, expires_at, used FROM pair_codes WHERE code=?"
            ).use { ps ->
                ps.setString(1, code)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null
                    else Triple(rs.getString(1), rs.getLong(2), rs.getInt(3))
                }
            } ?: return@synchronized null

            val (accountId, expiresAt, used) = row
            if (used != 0 || expiresAt < System.currentTimeMillis()) return@synchronized null

            val name = c.prepareStatement("SELECT name FROM accounts WHERE id=?").use { ps ->
                ps.setString(1, accountId)
                ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else return@synchronized null }
            }

            c.prepareStatement("UPDATE pair_codes SET used=1 WHERE code=?").use { ps ->
                ps.setString(1, code)
                ps.executeUpdate()
            }

            val token = UUID.randomUUID().toString().replace("-", "") +
                UUID.randomUUID().toString().replace("-", "")
            c.prepareStatement(
                "INSERT INTO tokens(token,account_id,device_id,device_name,created_at) VALUES(?,?,?,?,?)"
            ).use { ps ->
                ps.setString(1, token)
                ps.setString(2, accountId)
                ps.setString(3, deviceId)
                ps.setString(4, deviceName)
                ps.setLong(5, System.currentTimeMillis())
                ps.executeUpdate()
            }
            PairResponse(token, accountId, name, serverId())
        }
    }

    fun accountByToken(token: String): String? = synchronized(this) {
        connect().use { c ->
            c.prepareStatement("SELECT account_id FROM tokens WHERE token=?").use { ps ->
                ps.setString(1, token)
                ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
            }
        }
    }

    // ---------------- 拉取 ----------------

    fun changes(since: Long, limit: Int): ChangesResponse = synchronized(this) {
        connect().use { c ->
            val rows = c.prepareStatement(
                "SELECT id, entity, entity_id FROM change_seq WHERE id > ? ORDER BY id LIMIT ?"
            ).use { ps ->
                ps.setLong(1, since)
                ps.setInt(2, limit)
                ps.executeQuery().use { rs ->
                    val list = mutableListOf<Triple<Long, String, String>>()
                    while (rs.next()) list += Triple(rs.getLong(1), rs.getString(2), rs.getString(3))
                    list
                }
            }

            if (rows.isEmpty()) {
                return@synchronized ChangesResponse(serverId(), since, false)
            }

            val nextSeq = rows.last().first
            val tickets = mutableListOf<TicketDto>()
            val history = mutableListOf<HistoryDto>()
            val communities = mutableListOf<CommunityDto>()

            for ((_, entity, entityId) in rows.reversed().distinctBy { it.second to it.third }) {
                when (entity) {
                    "ticket" -> readTicket(c, entityId)?.let { tickets += it }
                    "history" -> readHistory(c, entityId)?.let { history += it }
                    "community" -> readCommunity(c, entityId)?.let { communities += it }
                }
            }

            val hasMore = c.createStatement().use { st ->
                st.executeQuery("SELECT 1 FROM change_seq WHERE id > $nextSeq LIMIT 1").use { it.next() }
            }
            ChangesResponse(serverId(), nextSeq, hasMore, tickets, history, communities)
        }
    }

    private fun readTicket(c: Connection, id: String): TicketDto? =
        c.prepareStatement("SELECT * FROM tickets WHERE id=?").use { ps ->
            ps.setString(1, id)
            ps.executeQuery().use { rs ->
                if (!rs.next()) null else TicketDto(
                    id = rs.getString("id"),
                    community = rs.getString("community"),
                    building = rs.getString("building"),
                    unit = rs.getString("unit"),
                    room = rs.getString("room"),
                    owner = rs.getString("owner"),
                    phone = rs.getString("phone"),
                    phone2 = rs.getString("phone2"),
                    content = rs.getString("content"),
                    status = rs.getString("status"),
                    contactNote = rs.getString("contact_note"),
                    assignee = rs.getString("assignee"),
                    source = rs.getString("source"),
                    rawText = rs.getString("raw_text"),
                    createdAt = rs.getLong("created_at"),
                    updatedAt = rs.getLong("updated_at"),
                    completedAt = rs.getLong("completed_at").takeIf { !rs.wasNull() },
                    visitAt = runCatching { rs.getLong("visit_at").takeIf { !rs.wasNull() } }.getOrNull(),
                    resultType = runCatching { rs.getString("result_type") }.getOrNull(),
                    resultNote = runCatching { rs.getString("result_note") }.getOrNull().orEmpty(),
                    deletedAt = rs.getLong("deleted_at").takeIf { !rs.wasNull() },
                    rev = rs.getInt("rev"),
                    deviceId = rs.getString("device_id"),
                    syncState = rs.getString("sync_state")
                )
            }
        }

    private fun readHistory(c: Connection, id: String): HistoryDto? =
        c.prepareStatement("SELECT * FROM ticket_history WHERE id=?").use { ps ->
            ps.setString(1, id)
            ps.executeQuery().use { rs ->
                if (!rs.next()) null else HistoryDto(
                    id = rs.getString("id"),
                    ticketId = rs.getString("ticket_id"),
                    operator = runCatching { rs.getString("operator") }.getOrNull().orEmpty(),
                    action = rs.getString("action"),
                    detail = rs.getString("detail"),
                    fieldName = rs.getString("field_name"),
                    before = rs.getString("before_val"),
                    after = rs.getString("after_val"),
                    deviceId = rs.getString("device_id"),
                    createdAt = rs.getLong("created_at")
                )
            }
        }

    private fun readCommunity(c: Connection, name: String): CommunityDto? =
        c.prepareStatement("SELECT name, deleted_at, rev FROM communities WHERE name=?").use { ps ->
            ps.setString(1, name)
            ps.executeQuery().use { rs ->
                if (!rs.next()) null else CommunityDto(
                    name = rs.getString(1),
                    deletedAt = rs.getLong(2).takeIf { !rs.wasNull() },
                    rev = rs.getInt(3)
                )
            }
        }

    // ---------------- 推送 ----------------

    fun push(request: PushRequest, accountId: String): PushResponse = synchronized(this) {
        val results = mutableListOf<PushResult>()
        connect().use { c ->
            // 整个请求一个事务：工单、历史、变更序列、op_log 要么一起成功，要么遇到异常整体回滚
            c.autoCommit = false
            try {
                for (op in request.ops) {
                    val already = c.prepareStatement("SELECT result FROM op_log WHERE op_id=?").use { ps ->
                        ps.setString(1, op.opId)
                        ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
                    }
                    if (already != null) {
                        results += PushResult(opId = op.opId, status = "duplicate")
                        continue
                    }

                    val result = when (op.entity) {
                        "ticket" -> applyTicket(c, op, request.deviceId, accountId)
                        "community" -> applyCommunity(c, op)
                        else -> PushResult(op.opId, "error", message = "unknown entity: ${op.entity}")
                    }
                    c.prepareStatement("INSERT OR REPLACE INTO op_log(op_id,result,created_at) VALUES(?,?,?)").use { ps ->
                        ps.setString(1, op.opId)
                        ps.setString(2, result.status)
                        ps.setLong(3, System.currentTimeMillis())
                        ps.executeUpdate()
                    }
                    results += result
                }
                c.commit()
            } catch (e: Throwable) {
                runCatching { c.rollback() }
                throw e
            } finally {
                runCatching { c.autoCommit = true }
            }
        }
        // currentSeq() 会另开连接：必须等本请求事务提交后再取
        PushResponse(results, currentSeq())
    }

    private fun applyTicket(
        c: Connection,
        op: PushOp,
        deviceId: String,
        accountId: String
    ): PushResult {
        val incoming = op.entityData
            ?: return PushResult(op.opId, "error", message = "entityData 为空")

        val server = readTicket(c, op.id)
        if (server != null && server.rev != op.baseRev) {
            val changed = diffFields(server, incoming)
            return PushResult(
                opId = op.opId,
                status = "conflict",
                newRev = server.rev,
                server = server,
                fieldConflicts = changed
            )
        }

        val newRev = (server?.rev ?: 0) + 1
        val now = System.currentTimeMillis()
        val stored = incoming.copy(
            id = op.id,
            rev = newRev,
            deviceId = deviceId,
            updatedAt = if (incoming.updatedAt > 0) incoming.updatedAt else now,
            createdAt = if (incoming.createdAt > 0) incoming.createdAt else now,
            syncState = "SYNCED"
        )

        c.prepareStatement(
            """INSERT OR REPLACE INTO tickets
               (id,community,building,unit,room,owner,phone,phone2,content,status,contact_note,
                assignee,source,raw_text,created_at,updated_at,completed_at,visit_at,result_type,result_note,
                deleted_at,rev,device_id,sync_state)
               VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"""
        ).use { ps ->
            ps.setString(1, stored.id)
            ps.setString(2, stored.community)
            ps.setString(3, stored.building)
            ps.setString(4, stored.unit)
            ps.setString(5, stored.room)
            ps.setString(6, stored.owner)
            ps.setString(7, stored.phone)
            ps.setString(8, stored.phone2)
            ps.setString(9, stored.content)
            ps.setString(10, stored.status)
            ps.setString(11, stored.contactNote)
            ps.setString(12, stored.assignee)
            ps.setString(13, stored.source)
            ps.setString(14, stored.rawText)
            ps.setLong(15, stored.createdAt)
            ps.setLong(16, stored.updatedAt)
            if (stored.completedAt == null) ps.setNull(17, java.sql.Types.INTEGER) else ps.setLong(17, stored.completedAt)
            if (stored.visitAt == null) ps.setNull(18, java.sql.Types.INTEGER) else ps.setLong(18, stored.visitAt)
            ps.setString(19, stored.resultType)
            ps.setString(20, stored.resultNote)
            if (stored.deletedAt == null) ps.setNull(21, java.sql.Types.INTEGER) else ps.setLong(21, stored.deletedAt)
            ps.setInt(22, stored.rev)
            ps.setString(23, stored.deviceId)
            ps.setString(24, stored.syncState)
            ps.executeUpdate()
        }

        val seq = nextSeq(c, "ticket", stored.id, newRev, deviceId)

        for (h in op.history) {
            val inserted = c.prepareStatement(
                """INSERT OR IGNORE INTO ticket_history
                   (id,ticket_id,operator,action,detail,field_name,before_val,after_val,device_id,created_at)
                   VALUES(?,?,?,?,?,?,?,?,?,?)"""
            ).use { ps ->
                ps.setString(1, h.id)
                ps.setString(2, op.id)
                ps.setString(3, h.operator)
                ps.setString(4, h.action)
                ps.setString(5, h.detail)
                ps.setString(6, h.fieldName)
                ps.setString(7, h.before)
                ps.setString(8, h.after)
                ps.setString(9, h.deviceId.ifBlank { deviceId })
                ps.setLong(10, if (h.createdAt > 0) h.createdAt else now)
                ps.executeUpdate()
            }
            // 历史按 ID 去重：被忽略的重复历史不再制造新的 change_seq 事件
            if (inserted > 0) nextSeq(c, "history", h.id, newRev, deviceId)
        }

        return PushResult(opId = op.opId, status = "applied", newRev = newRev, serverSeq = seq)
    }

    private fun applyCommunity(c: Connection, op: PushOp): PushResult {
        val incoming = op.community
            ?: return PushResult(op.opId, "error", message = "community 为空")
        val existing = readCommunity(c, incoming.name)
        if (existing != null && existing.rev != op.baseRev) {
            return PushResult(
                opId = op.opId,
                status = "conflict",
                newRev = existing.rev,
                fieldConflicts = listOf("name", "deletedAt")
            )
        }
        val newRev = (existing?.rev ?: 0) + 1
        c.prepareStatement("INSERT OR REPLACE INTO communities(name,deleted_at,rev) VALUES(?,?,?)").use { ps ->
            ps.setString(1, incoming.name)
            if (incoming.deletedAt == null) ps.setNull(2, java.sql.Types.INTEGER) else ps.setLong(2, incoming.deletedAt)
            ps.setInt(3, newRev)
            ps.executeUpdate()
        }
        val seq = nextSeq(c, "community", incoming.name, newRev, "")
        return PushResult(op.opId, "applied", newRev, seq)
    }

    private fun nextSeq(
        c: Connection,
        entity: String,
        entityId: String,
        rev: Int,
        deviceId: String
    ): Long {
        c.prepareStatement(
            "INSERT INTO change_seq(entity,entity_id,rev,origin_device,changed_at) VALUES(?,?,?,?,?)"
        ).use { ps ->
            ps.setString(1, entity)
            ps.setString(2, entityId)
            ps.setInt(3, rev)
            ps.setString(4, deviceId)
            ps.setLong(5, System.currentTimeMillis())
            ps.executeUpdate()
        }
        return c.createStatement().use { st ->
            st.executeQuery("SELECT last_insert_rowid()").use { rs -> if (rs.next()) rs.getLong(1) else 0L }
        }
    }

    private fun diffFields(server: TicketDto, incoming: TicketDto): List<String> {
        val changed = mutableListOf<String>()
        if (server.community != incoming.community) changed += "community"
        if (server.building != incoming.building) changed += "building"
        if (server.unit != incoming.unit) changed += "unit"
        if (server.room != incoming.room) changed += "room"
        if (server.owner != incoming.owner) changed += "owner"
        if (server.phone != incoming.phone) changed += "phone"
        if (server.phone2 != incoming.phone2) changed += "phone2"
        if (server.content != incoming.content) changed += "content"
        if (server.status != incoming.status) changed += "status"
        if (server.contactNote != incoming.contactNote) changed += "contactNote"
        if (server.assignee != incoming.assignee) changed += "assignee"
        if (server.visitAt != incoming.visitAt) changed += "visitAt"
        if (server.resultType != incoming.resultType) changed += "resultType"
        if (server.resultNote != incoming.resultNote) changed += "resultNote"
        if (server.deletedAt != incoming.deletedAt) changed += "deletedAt"
        return changed
    }

    // ---------------- 操作人绑定（取代配对码） ----------------

    /** 旧流程绑定：仅 BIND_APPROVAL=false 时使用，行为与之前一致（不吊销旧 token）。 */
    fun bind(request: BindRequest): BindResponse = synchronized(this) {
        val name = request.operatorName.trim()
        require(name.isNotEmpty()) { "操作人不能为空" }
        val sid = serverId()
        connect().use { c ->
            issueBinding(
                c, name, request.deviceId, request.deviceName, System.currentTimeMillis(),
                revokeOldTokens = false, serverId = sid
            )
        }
    }

    private data class BindRow(
        val operatorName: String,
        val deviceName: String,
        val status: String,
        val keyHash: String,
        val token: String?
    )

    /**
     * 审批模式下的绑定申请。
     * - 只保存申请密钥的 SHA-256；
     * - 只有 deviceId + keyHash + operatorName 全部匹配，才返回已批准 token；
     * - 操作人变化 → 重新进入 pending，旧授权在审批前保持有效；
     * - 被拒绝后轮询不会自动复活，只有用户主动重新申请（resubmit=true）才重新 pending。
     */
    fun submitBind(request: BindRequest): BindOutcome = synchronized(this) {
        val name = request.operatorName.trim()
        val key = request.requestKey
        if (name.isEmpty() || key.length !in 32..128) return@synchronized BindOutcome.NeedsKey
        val keyHash = PasswordHasher.sha256Hex(key)
        val now = System.currentTimeMillis()
        connect().use { c ->
            val row = c.prepareStatement(
                "SELECT operator_name, device_name, status, key_hash, token FROM bind_requests WHERE device_id=?"
            ).use { ps ->
                ps.setString(1, request.deviceId)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null else BindRow(
                        operatorName = rs.getString(1),
                        deviceName = rs.getString(2),
                        status = rs.getString(3),
                        keyHash = rs.getString(4),
                        token = rs.getString(5)
                    )
                }
            }
            if (row == null) {
                insertPendingBind(c, request.deviceId, name, request.deviceName, keyHash, now)
                return@synchronized BindOutcome.Pending
            }
            if (!PasswordHasher.constantTimeEquals(row.keyHash, keyHash)) {
                return@synchronized BindOutcome.Conflict
            }
            when (row.status) {
                "approved" -> {
                    if (row.operatorName == name && !row.token.isNullOrBlank()) {
                        val operatorId = operatorIdByName(c, name)
                        if (operatorId != null) {
                            BindOutcome.Approved(BindResponse(row.token, operatorId, name, serverId()))
                        } else {
                            resetPendingBind(c, request.deviceId, name, request.deviceName, now)
                            BindOutcome.Pending
                        }
                    } else {
                        resetPendingBind(c, request.deviceId, name, request.deviceName, now)
                        BindOutcome.Pending
                    }
                }
                "pending" -> {
                    if (row.operatorName != name || row.deviceName != request.deviceName) {
                        c.prepareStatement(
                            "UPDATE bind_requests SET operator_name=?, device_name=? WHERE device_id=? AND status='pending'"
                        ).use { ps ->
                            ps.setString(1, name); ps.setString(2, request.deviceName); ps.setString(3, request.deviceId)
                            ps.executeUpdate()
                        }
                    }
                    BindOutcome.Pending
                }
                "rejected" -> {
                    if (request.resubmit) {
                        resetPendingBind(c, request.deviceId, name, request.deviceName, now)
                        BindOutcome.Pending
                    } else {
                        BindOutcome.Rejected
                    }
                }
                else -> BindOutcome.Conflict
            }
        }
    }

    private fun insertPendingBind(c: Connection, deviceId: String, name: String, deviceName: String, keyHash: String, now: Long) {
        c.prepareStatement(
            """INSERT OR REPLACE INTO bind_requests(device_id, operator_name, device_name, status, key_hash, token, created_at, resolved_at)
               VALUES(?,?,?,'pending',?,NULL,?,NULL)"""
        ).use { ps ->
            ps.setString(1, deviceId); ps.setString(2, name); ps.setString(3, deviceName)
            ps.setString(4, keyHash); ps.setLong(5, now); ps.executeUpdate()
        }
    }

    private fun resetPendingBind(c: Connection, deviceId: String, name: String, deviceName: String, now: Long) {
        c.prepareStatement(
            """UPDATE bind_requests SET operator_name=?, device_name=?, status='pending', token=NULL,
                      created_at=?, resolved_at=NULL WHERE device_id=?"""
        ).use { ps ->
            ps.setString(1, name); ps.setString(2, deviceName); ps.setLong(3, now)
            ps.setString(4, deviceId); ps.executeUpdate()
        }
    }

    private fun operatorIdByName(c: Connection, name: String): String? =
        c.prepareStatement("SELECT id FROM operators WHERE name=?").use { ps ->
            ps.setString(1, name)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
        }

    /**
     * 管理员批准绑定申请：操作人创建/设备更新/旧 Token 吊销/新 Token 创建/申请状态更新
     * 全部在同一个 SQLite 事务内；重复批准（状态已不是 pending）直接返回 false。
     */
    fun approveBind(deviceId: String): Boolean = synchronized(this) {
        // 事务外取 serverId（会写 meta；不能在事务连接内另开连接写库，否则 SQLITE_BUSY）
        val sid = serverId()
        connect().use { c ->
            c.autoCommit = false
            try {
                val row = c.prepareStatement(
                    "SELECT operator_name, device_name, status FROM bind_requests WHERE device_id=?"
                ).use { ps ->
                    ps.setString(1, deviceId)
                    ps.executeQuery().use { rs ->
                        if (!rs.next()) null else Triple(rs.getString(1), rs.getString(2), rs.getString(3))
                    }
                }
                if (row == null || row.third != "pending") {
                    c.rollback()
                    return@synchronized false
                }
                val now = System.currentTimeMillis()
                val response = issueBinding(
                    c, row.first, deviceId, row.second, now,
                    revokeOldTokens = true, serverId = sid
                )
                val updated = c.prepareStatement(
                    "UPDATE bind_requests SET status='approved', token=?, resolved_at=? WHERE device_id=? AND status='pending'"
                ).use { ps ->
                    ps.setString(1, response.token); ps.setLong(2, now); ps.setString(3, deviceId)
                    ps.executeUpdate()
                }
                if (updated != 1) {
                    c.rollback()
                    return@synchronized false
                }
                c.commit()
                true
            } catch (e: Exception) {
                runCatching { c.rollback() }
                throw e
            }
        }
    }

    fun rejectBind(deviceId: String): Boolean = synchronized(this) {
        connect().use { c ->
            c.prepareStatement(
                "UPDATE bind_requests SET status='rejected', resolved_at=? WHERE device_id=? AND status='pending'"
            ).use { ps ->
                ps.setLong(1, System.currentTimeMillis()); ps.setString(2, deviceId)
                ps.executeUpdate() == 1
            }
        }
    }

    fun pendingBinds(): List<PendingBindRow> = synchronized(this) {
        connect().use { c ->
            c.createStatement().use { st ->
                st.executeQuery(
                    "SELECT device_id, operator_name, device_name, created_at FROM bind_requests WHERE status='pending' ORDER BY created_at"
                ).use { rs ->
                    val list = mutableListOf<PendingBindRow>()
                    while (rs.next()) {
                        list += PendingBindRow(rs.getString(1), rs.getString(2), rs.getString(3), rs.getLong(4))
                    }
                    list
                }
            }
        }
    }

    /** 共用：建/取操作人 → 写设备与设备历史 → （可选）吊销旧 token → 发新 token */
    private fun issueBinding(
        c: Connection,
        name: String,
        deviceId: String,
        deviceName: String,
        now: Long,
        revokeOldTokens: Boolean,
        serverId: String
    ): BindResponse {
        val operatorId = operatorIdByName(c, name) ?: run {
            val id = UUID.randomUUID().toString()
            c.prepareStatement("INSERT INTO operators(id,name,created_at) VALUES(?,?,?)").use { ps ->
                ps.setString(1, id); ps.setString(2, name); ps.setLong(3, now); ps.executeUpdate()
            }
            id
        }

        c.prepareStatement(
            """INSERT INTO devices(device_id,operator_id,device_name,bound_at,last_seen)
               VALUES(?,?,?,?,?)
               ON CONFLICT(device_id) DO UPDATE SET
                 operator_id=excluded.operator_id,
                 device_name=excluded.device_name,
                 last_seen=excluded.last_seen"""
        ).use { ps ->
            ps.setString(1, deviceId); ps.setString(2, operatorId); ps.setString(3, deviceName)
            ps.setLong(4, now); ps.setLong(5, now); ps.executeUpdate()
        }

        c.prepareStatement(
            """INSERT INTO device_history(operator_id,device_id,device_name,first_seen,last_seen)
               VALUES(?,?,?,?,?)
               ON CONFLICT(operator_id,device_id) DO UPDATE SET
                 device_name=excluded.device_name,
                 last_seen=excluded.last_seen"""
        ).use { ps ->
            ps.setString(1, operatorId); ps.setString(2, deviceId); ps.setString(3, deviceName)
            ps.setLong(4, now); ps.setLong(5, now); ps.executeUpdate()
        }

        if (revokeOldTokens) {
            c.prepareStatement("DELETE FROM tokens WHERE device_id=?").use { ps ->
                ps.setString(1, deviceId); ps.executeUpdate()
            }
        }

        val token = UUID.randomUUID().toString().replace("-", "") +
            UUID.randomUUID().toString().replace("-", "")
        c.prepareStatement(
            "INSERT INTO tokens(token,account_id,device_id,device_name,created_at) VALUES(?,?,?,?,?)"
        ).use { ps ->
            ps.setString(1, token); ps.setString(2, operatorId); ps.setString(3, deviceId)
            ps.setString(4, deviceName); ps.setLong(5, now); ps.executeUpdate()
        }
        return BindResponse(token, operatorId, name, serverId)
    }

    /** token -> 操作人（并刷新设备最后在线时间） */
    fun operatorByToken(token: String): OperatorDto? = synchronized(this) {
        connect().use { c ->
            val row = c.prepareStatement("SELECT account_id, device_id FROM tokens WHERE token=?").use { ps ->
                ps.setString(1, token)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) null else rs.getString(1) to rs.getString(2)
                }
            } ?: return@synchronized null
            val (operatorId, deviceId) = row
            c.prepareStatement("UPDATE devices SET last_seen=? WHERE device_id=?").use { ps ->
                ps.setLong(1, System.currentTimeMillis()); ps.setString(2, deviceId); ps.executeUpdate()
            }
            val name = c.prepareStatement("SELECT name, created_at FROM operators WHERE id=?").use { ps ->
                ps.setString(1, operatorId)
                ps.executeQuery().use { rs ->
                    if (rs.next()) rs.getString(1) to rs.getLong(2) else null
                }
            } ?: return@synchronized null
            OperatorDto(operatorId, name.first, name.second)
        }
    }

    fun listOperators(): List<OperatorDto> = synchronized(this) {
        connect().use { c ->
            val devices = mutableMapOf<String, MutableList<DeviceDto>>()
            c.createStatement().use { st ->
                st.executeQuery(
                    """SELECT d.device_id, d.device_name, d.operator_id, d.bound_at, d.last_seen, o.name
                       FROM devices d JOIN operators o ON o.id = d.operator_id
                       ORDER BY d.last_seen DESC"""
                ).use { rs ->
                    while (rs.next()) {
                        val opId = rs.getString("operator_id")
                        devices.getOrPut(opId) { mutableListOf() } += DeviceDto(
                            deviceId = rs.getString("device_id"),
                            deviceName = rs.getString("device_name"),
                            operatorName = rs.getString("name"),
                            boundAt = rs.getLong("bound_at"),
                            lastSeen = rs.getLong("last_seen")
                        )
                    }
                }
            }
            val historic = mutableMapOf<String, MutableList<DeviceDto>>()
            c.createStatement().use { st ->
                st.executeQuery(
                    """SELECT d.operator_id, d.device_id, d.device_name, d.first_seen, d.last_seen, o.name
                       FROM device_history d JOIN operators o ON o.id = d.operator_id
                       ORDER BY d.last_seen DESC"""
                ).use { rs ->
                    while (rs.next()) {
                        historic.getOrPut(rs.getString("operator_id")) { mutableListOf() } += DeviceDto(
                            deviceId = rs.getString("device_id"),
                            deviceName = rs.getString("device_name"),
                            operatorName = rs.getString("name"),
                            boundAt = rs.getLong("first_seen"),
                            lastSeen = rs.getLong("last_seen")
                        )
                    }
                }
            }
            c.createStatement().use { st ->
                st.executeQuery("SELECT id, name, created_at FROM operators ORDER BY created_at").use { rs ->
                    val list = mutableListOf<OperatorDto>()
                    while (rs.next()) {
                        val id = rs.getString(1)
                        list += OperatorDto(
                            id, rs.getString(2), rs.getLong(3),
                            devices[id].orEmpty(), historic[id].orEmpty()
                        )
                    }
                    list
                }
            }
        }
    }

    fun unbindDevice(deviceId: String) = synchronized(this) {
        connect().use { c ->
            c.prepareStatement("DELETE FROM devices WHERE device_id=?").use { ps ->
                ps.setString(1, deviceId); ps.executeUpdate()
            }
            c.prepareStatement("DELETE FROM tokens WHERE device_id=?").use { ps ->
                ps.setString(1, deviceId); ps.executeUpdate()
            }
            // 同时清掉绑定申请，避免解绑后还能用旧申请换回 token
            c.prepareStatement("DELETE FROM bind_requests WHERE device_id=?").use { ps ->
                ps.setString(1, deviceId); ps.executeUpdate()
            }
        }
        Unit
    }

    // ---------------- App 更新中心 ----------------

    /**
     * 新增一个上传的 APK 记录（草稿）。version_code 已存在时返回 false，绝不覆盖已有包。
     * fileName 是相对 /data/apk 的文件名。
     */
    fun insertAppRelease(
        versionCode: Int,
        versionName: String,
        notes: String,
        fileName: String,
        sha256: String,
        size: Long,
        mandatory: Boolean,
        now: Long
    ): Boolean = synchronized(this) {
        connect().use { c ->
            c.prepareStatement(
                """INSERT OR IGNORE INTO app_releases(version_code,version_name,notes,file_name,sha256,size,mandatory,status,uploaded_at)
                   VALUES(?,?,?,?,?,?,?,'draft',?)"""
            ).use { ps ->
                ps.setInt(1, versionCode)
                ps.setString(2, versionName)
                ps.setString(3, notes)
                ps.setString(4, fileName)
                ps.setString(5, sha256)
                ps.setLong(6, size)
                ps.setInt(7, if (mandatory) 1 else 0)
                ps.setLong(8, now)
                ps.executeUpdate() > 0
            }
        }
    }

    fun appReleases(): List<AppReleaseRow> = synchronized(this) {
        connect().use { c ->
            c.createStatement().use { st ->
                st.executeQuery(
                    "SELECT version_code, version_name, notes, file_name, sha256, size, mandatory, status, uploaded_at, published_at, withdrawn_at FROM app_releases ORDER BY version_code DESC"
                ).use { rs ->
                    val list = mutableListOf<AppReleaseRow>()
                    while (rs.next()) list += rs.toAppReleaseRow()
                    list
                }
            }
        }
    }

    fun appRelease(versionCode: Int): AppReleaseRow? = synchronized(this) {
        connect().use { c ->
            c.prepareStatement(
                "SELECT version_code, version_name, notes, file_name, sha256, size, mandatory, status, uploaded_at, published_at, withdrawn_at FROM app_releases WHERE version_code=?"
            ).use { ps ->
                ps.setInt(1, versionCode)
                ps.executeQuery().use { rs -> if (rs.next()) rs.toAppReleaseRow() else null }
            }
        }
    }

    /** 当前已发布的版本（同一时刻最多一个） */
    fun publishedAppRelease(): AppReleaseRow? = synchronized(this) {
        connect().use { c ->
            c.createStatement().use { st ->
                st.executeQuery(
                    "SELECT version_code, version_name, notes, file_name, sha256, size, mandatory, status, uploaded_at, published_at, withdrawn_at FROM app_releases WHERE status='published' ORDER BY published_at DESC LIMIT 1"
                ).use { rs -> if (rs.next()) rs.toAppReleaseRow() else null }
            }
        }
    }

    fun maxAppVersionCode(): Int = synchronized(this) {
        connect().use { c ->
            c.createStatement().use { st ->
                st.executeQuery("SELECT COALESCE(MAX(version_code),0) FROM app_releases").use { rs ->
                    if (rs.next()) rs.getInt(1) else 0
                }
            }
        }
    }

    /** 发布：同一事务内把其它已发布版本撤回，再发布目标版本（仅 draft/withdrawn 可发布）。 */
    fun publishAppRelease(versionCode: Int, now: Long): Boolean = synchronized(this) {
        connect().use { c ->
            c.autoCommit = false
            try {
                val targetStatus = c.prepareStatement("SELECT status FROM app_releases WHERE version_code=?").use { ps ->
                    ps.setInt(1, versionCode)
                    ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
                }
                if (targetStatus != "draft" && targetStatus != "withdrawn") {
                    c.rollback()
                    return@synchronized false
                }
                c.prepareStatement(
                    "UPDATE app_releases SET status='withdrawn', withdrawn_at=? WHERE status='published' AND version_code<>?"
                ).use { ps ->
                    ps.setLong(1, now); ps.setInt(2, versionCode); ps.executeUpdate()
                }
                val updated = c.prepareStatement(
                    "UPDATE app_releases SET status='published', published_at=?, withdrawn_at=NULL WHERE version_code=? AND status IN ('draft','withdrawn')"
                ).use { ps ->
                    ps.setLong(1, now); ps.setInt(2, versionCode); ps.executeUpdate()
                }
                if (updated != 1) {
                    c.rollback()
                    return@synchronized false
                }
                c.commit()
                true
            } catch (e: Exception) {
                runCatching { c.rollback() }
                throw e
            } finally {
                runCatching { c.autoCommit = true }
            }
        }
    }

    fun withdrawAppRelease(versionCode: Int, now: Long): Boolean = synchronized(this) {
        connect().use { c ->
            c.prepareStatement(
                "UPDATE app_releases SET status='withdrawn', withdrawn_at=? WHERE version_code=? AND status='published'"
            ).use { ps ->
                ps.setLong(1, now); ps.setInt(2, versionCode)
                ps.executeUpdate() == 1
            }
        }
    }

    private fun java.sql.ResultSet.toAppReleaseRow(): AppReleaseRow = AppReleaseRow(
        versionCode = getInt(1),
        versionName = getString(2),
        notes = getString(3),
        fileName = getString(4),
        sha256 = getString(5),
        size = getLong(6),
        mandatory = getInt(7) != 0,
        status = getString(8),
        uploadedAt = getLong(9),
        publishedAt = getLong(10).takeIf { !wasNull() },
        withdrawnAt = getLong(11).takeIf { !wasNull() }
    )

    // ---------------- 管理密码（可在后台自行修改） ----------------

    fun adminPasswordRecord(): String? = synchronized(this) {
        connect().use { c ->
            c.prepareStatement("SELECT value FROM meta WHERE key='adminPassword'").use { ps ->
                ps.executeQuery().use { rs -> if (rs.next()) rs.getString(1) else null }
            }
        }
    }

    fun setAdminPassword(salt: String, hash: String) = synchronized(this) {
        connect().use { c ->
            c.prepareStatement("INSERT OR REPLACE INTO meta(key,value) VALUES('adminPassword',?)").use { ps ->
                ps.setString(1, "$salt:$hash"); ps.executeUpdate()
            }
        }
        Unit
    }

    /** 存完整口令哈希记录（PBKDF2 新格式或历史格式） */
    fun setAdminPasswordHash(record: String) = synchronized(this) {
        connect().use { c ->
            c.prepareStatement("INSERT OR REPLACE INTO meta(key,value) VALUES('adminPassword',?)").use { ps ->
                ps.setString(1, record); ps.executeUpdate()
            }
        }
        Unit
    }

    // ---------------- 后台查看工单 ----------------

    data class AdminTicketRow(
        val ticket: TicketDto,
        val lastOperator: String
    )

    fun adminTickets(
        status: String? = null,
        keyword: String? = null,
        includeDeleted: Boolean = false,
        limit: Int = 300
    ): List<AdminTicketRow> = synchronized(this) {
        connect().use { c ->
            val where = mutableListOf<String>()
            val args = mutableListOf<Any>()
            if (!includeDeleted) where += "t.deleted_at IS NULL"
            if (!status.isNullOrBlank()) {
                where += "t.status = ?"
                args += status
            }
            if (!keyword.isNullOrBlank()) {
                where += "(t.community LIKE ? OR t.building LIKE ? OR t.room LIKE ? OR t.owner LIKE ? OR t.phone LIKE ? OR t.content LIKE ?)"
                repeat(6) { args += "%${keyword.trim()}%" }
            }
            val sql = """
                SELECT t.*, (
                    SELECT h.operator FROM ticket_history h
                    WHERE h.ticket_id = t.id ORDER BY h.created_at DESC LIMIT 1
                ) AS last_operator
                FROM tickets t
                ${if (where.isEmpty()) "" else "WHERE " + where.joinToString(" AND ")}
                ORDER BY t.updated_at DESC
                LIMIT $limit
            """.trimIndent()
            c.prepareStatement(sql).use { ps ->
                args.forEachIndexed { i, v -> ps.setString(i + 1, v.toString()) }
                ps.executeQuery().use { rs ->
                    val rows = mutableListOf<AdminTicketRow>()
                    while (rs.next()) {
                        val statusLabel = rs.getString("status")
                        rows += AdminTicketRow(
                            TicketDto(
                                id = rs.getString("id"),
                                community = rs.getString("community"),
                                building = rs.getString("building"),
                                unit = rs.getString("unit"),
                                room = rs.getString("room"),
                                owner = rs.getString("owner"),
                                phone = rs.getString("phone"),
                                phone2 = rs.getString("phone2"),
                                content = rs.getString("content"),
                                status = statusLabel,
                                contactNote = rs.getString("contact_note"),
                                assignee = rs.getString("assignee"),
                                createdAt = rs.getLong("created_at"),
                                updatedAt = rs.getLong("updated_at"),
                                completedAt = runCatching {
                                    rs.getLong("completed_at").takeIf { !rs.wasNull() }
                                }.getOrNull(),
                                visitAt = runCatching {
                                    rs.getLong("visit_at").takeIf { !rs.wasNull() }
                                }.getOrNull(),
                                resultType = runCatching { rs.getString("result_type") }.getOrNull(),
                                resultNote = runCatching {
                                    rs.getString("result_note")
                                }.getOrNull().orEmpty(),
                                deletedAt = rs.getObject("deleted_at")?.let { rs.getLong("deleted_at") },
                                rev = rs.getInt("rev")
                            ),
                            rs.getString("last_operator").orEmpty()
                        )
                    }
                    rows
                }
            }
        }
    }

    fun ticketCounts(): Map<String, Int> = synchronized(this) {
        connect().use { c ->
            c.createStatement().use { st ->
                st.executeQuery(
                    "SELECT status, COUNT(*) AS n FROM tickets WHERE deleted_at IS NULL GROUP BY status"
                ).use { rs ->
                    val map = mutableMapOf<String, Int>()
                    while (rs.next()) map[rs.getString(1)] = rs.getInt(2)
                    map
                }
            }
        }
    }

    /** 查询单张工单在服务端的状态（是否存在 / 是否已删除） */
    fun ticketState(id: String): Pair<Boolean, Boolean> = synchronized(this) {
        connect().use { c ->
            c.prepareStatement("SELECT deleted_at FROM tickets WHERE id=?").use { ps ->
                ps.setString(1, id)
                ps.executeQuery().use { rs ->
                    if (!rs.next()) false to false
                    else true to (rs.getObject("deleted_at") != null)
                }
            }
        }
    }
}
