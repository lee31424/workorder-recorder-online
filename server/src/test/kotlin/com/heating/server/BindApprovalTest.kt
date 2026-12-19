package com.heating.server

import java.nio.file.Files
import java.util.Base64
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BindApprovalTest {

    private fun newDb(): Db {
        val dir = Files.createTempDirectory("heating-sync-test")
        return Db(dir.resolve("sync.db").toString())
    }

    private fun key(): String {
        val bytes = ByteArray(32)
        for (i in bytes.indices) bytes[i] = (i + 1).toByte()
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    private fun request(
        deviceId: String = "device-1",
        operatorName: String = "操作人A",
        requestKey: String = key(),
        resubmit: Boolean = false
    ) = BindRequest(
        operatorName = operatorName,
        deviceId = deviceId,
        deviceName = "测试机",
        requestKey = requestKey,
        resubmit = resubmit
    )

    @Test
    fun `缺少申请密钥不会被受理`() {
        val db = newDb()
        assertIs<BindOutcome.NeedsKey>(db.submitBind(request(requestKey = "")))
        assertIs<BindOutcome.NeedsKey>(db.submitBind(request(requestKey = "short")))
        assertTrue(db.pendingBinds().isEmpty())
    }

    @Test
    fun `首次申请为 pending 且不创建授权`() {
        val db = newDb()
        assertIs<BindOutcome.Pending>(db.submitBind(request()))
        val pending = db.pendingBinds()
        assertEquals(1, pending.size)
        assertEquals("操作人A", pending[0].operatorName)
        assertTrue(db.listOperators().isEmpty())
        // 重复轮询仍是同一个申请，不新增行
        assertIs<BindOutcome.Pending>(db.submitBind(request()))
        assertEquals(1, db.pendingBinds().size)
    }

    @Test
    fun `服务器只保存申请密钥的哈希`() {
        val db = newDb()
        val plainKey = key()
        assertIs<BindOutcome.Pending>(db.submitBind(request(requestKey = plainKey)))
        val stored = java.sql.DriverManager.getConnection(
            "jdbc:sqlite:" + dbPathOf(db)
        ).use { c ->
            c.createStatement().use { st ->
                st.executeQuery("SELECT key_hash FROM bind_requests WHERE device_id='device-1'").use { rs ->
                    assertTrue(rs.next())
                    rs.getString(1)
                }
            }
        }
        assertEquals(PasswordHasher.sha256Hex(plainKey), stored)
        assertFalse(stored.contains(plainKey))
        assertEquals(64, stored.length)
    }

    /** 通过反射拿到 Db 的数据库路径，用于校验落库内容。 */
    private fun dbPathOf(db: Db): String {
        val field = Db::class.java.getDeclaredField("path")
        field.isAccessible = true
        return field.get(db) as String
    }

    @Test
    fun `批准后才能用相同 deviceId 密钥 操作人 领取 token`() {
        val db = newDb()
        val plainKey = key()
        assertIs<BindOutcome.Pending>(db.submitBind(request(requestKey = plainKey)))
        val pending = db.pendingBinds().single()
        assertTrue(db.approveBind(pending.deviceId))

        val approved = db.submitBind(request(requestKey = plainKey))
        assertIs<BindOutcome.Approved>(approved)
        val token = approved.response.token
        assertTrue(token.isNotBlank())
        assertEquals("操作人A", approved.response.operatorName)

        // 新 token 可用
        val operator = db.operatorByToken(token)
        assertNotNull(operator)
        assertEquals("操作人A", operator.name)
        val listed = db.listOperators().single { it.name == "操作人A" }
        assertEquals(1, listed.devices.size)
        assertEquals("device-1", listed.devices[0].deviceId)

        // 重复批准只能成功一次，不会多发 token
        assertFalse(db.approveBind("device-1"))
        val again = db.submitBind(request(requestKey = plainKey))
        assertIs<BindOutcome.Approved>(again)
        assertEquals(token, again.response.token)
        // 申请密钥错误不能领取
        assertIs<BindOutcome.Conflict>(db.submitBind(request(requestKey = key() + "x")))
        // 无密钥 / 旧版客户端不能领取
        assertIs<BindOutcome.NeedsKey>(db.submitBind(request(requestKey = "")))
    }

    @Test
    fun `更换操作人需要重新审批且旧授权在审批前保持有效`() {
        val db = newDb()
        val plainKey = key()
        assertIs<BindOutcome.Pending>(db.submitBind(request(operatorName = "操作人A", requestKey = plainKey)))
        assertTrue(db.approveBind("device-1"))
        val old = (db.submitBind(request(operatorName = "操作人A", requestKey = plainKey)) as BindOutcome.Approved).response
        assertNotNull(db.operatorByToken(old.token))

        // 同一设备 + 同一密钥，换操作人：必须重新审批，不能返回旧 token
        val changed = db.submitBind(request(operatorName = "操作人B", requestKey = plainKey))
        assertIs<BindOutcome.Pending>(changed)
        assertEquals("操作人B", db.pendingBinds().single().operatorName)
        // 旧操作人 token 在批准前仍可用
        assertNotNull(db.operatorByToken(old.token))

        assertTrue(db.approveBind("device-1"))
        val newResp = (db.submitBind(request(operatorName = "操作人B", requestKey = plainKey)) as BindOutcome.Approved).response
        assertTrue(newResp.token != old.token)
        assertEquals("操作人B", newResp.operatorName)
        assertEquals("操作人B", db.operatorByToken(newResp.token)?.name)
        // 批准后旧 token 被吊销
        assertNull(db.operatorByToken(old.token))
        // 用旧操作人名 + 正确密钥再次请求：必须重新审批
        assertIs<BindOutcome.Pending>(db.submitBind(request(operatorName = "操作人A", requestKey = plainKey)))
    }

    @Test
    fun `被拒绝后轮询不会自动复活 主动重新申请才恢复`() {
        val db = newDb()
        val plainKey = key()
        assertIs<BindOutcome.Pending>(db.submitBind(request(requestKey = plainKey)))
        assertTrue(db.rejectBind("device-1"))
        assertIs<BindOutcome.Rejected>(db.submitBind(request(requestKey = plainKey)))
        // resubmit=true 重新进入 pending
        assertIs<BindOutcome.Pending>(db.submitBind(request(requestKey = plainKey, resubmit = true)))
        assertEquals(1, db.pendingBinds().size)
        // 拒绝不存在的申请返回 false
        assertFalse(db.rejectBind("no-such-device"))
    }

    @Test
    fun `解绑设备同时清除申请记录与 token`() {
        val db = newDb()
        val plainKey = key()
        assertIs<BindOutcome.Pending>(db.submitBind(request(requestKey = plainKey)))
        assertTrue(db.approveBind("device-1"))
        val token = (db.submitBind(request(requestKey = plainKey)) as BindOutcome.Approved).response.token
        assertNotNull(db.operatorByToken(token))

        db.unbindDevice("device-1")
        assertNull(db.operatorByToken(token))
        assertTrue(db.pendingBinds().isEmpty())
        // 解绑后同一设备 + 密钥重新申请，不会直接拿回旧 token
        assertIs<BindOutcome.Pending>(db.submitBind(request(requestKey = plainKey)))
    }

    @Test
    fun `旧流程 bind 保持原有行为`() {
        val db = newDb()
        val response = db.bind(BindRequest("旧操作人", "legacy-device", "旧机"))
        assertTrue(response.token.isNotBlank())
        assertEquals("旧操作人", db.operatorByToken(response.token)?.name)
        // 旧流程不产生审批记录
        assertTrue(db.pendingBinds().isEmpty())
    }

    @Test
    fun `不同设备互不影响`() {
        val db = newDb()
        val k1 = key()
        assertIs<BindOutcome.Pending>(db.submitBind(request(deviceId = "device-1", requestKey = k1)))
        assertTrue(db.approveBind("device-1"))
        val token1 = (db.submitBind(request(deviceId = "device-1", requestKey = k1)) as BindOutcome.Approved).response.token
        assertIs<BindOutcome.Pending>(db.submitBind(request(deviceId = "device-2", operatorName = "操作人C", requestKey = k1)))
        // device-2 用 device-1 的密钥也领不到 device-1 的 token（按 device_id 查行）
        assertIs<BindOutcome.Pending>(db.submitBind(request(deviceId = "device-2", operatorName = "操作人C", requestKey = k1)))
        assertEquals(1, db.pendingBinds().size)
        assertNotNull(db.operatorByToken(token1))
    }
}
