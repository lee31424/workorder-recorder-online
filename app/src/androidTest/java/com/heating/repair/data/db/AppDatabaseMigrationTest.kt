package com.heating.repair.data.db

import android.content.Context
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Room schema 1→6 真实迁移测试（instrumented，用 MigrationTestHelper 按版本建库并执行真实 Migration）。
 * 每个起始版本分别验证：工单/历史/删除状态/rev/syncedSnapshot/operator/synced 与新字段。
 */
@RunWith(AndroidJUnit4::class)
class AppDatabaseMigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java
    )

    private val allMigrations = arrayOf(
        AppDatabase.MIGRATION_1_2,
        AppDatabase.MIGRATION_2_3,
        AppDatabase.MIGRATION_3_4,
        AppDatabase.MIGRATION_4_5,
        AppDatabase.MIGRATION_5_6
    )

    private val snapshotV3 = "{\"owner\":\"张业主\",\"_baseRev\":\"3\"}"

    private fun insertTicket(
        db: SupportSQLiteDatabase, version: Int, id: String, community: String,
        status: String, deletedAt: Long?, rev: Int
    ) {
        val cols = mutableListOf(
            "id", "community", "building", "unit", "room", "owner", "phone", "phone2",
            "content", "status", "contactNote", "assignee", "source", "rawText",
            "createdAt", "updatedAt", "completedAt", "deletedAt", "rev", "deviceId", "syncState"
        )
        val vals = mutableListOf<Any?>(
            id, community, "3号楼", "2单元", "501", "张业主", "13800000001", "",
            "暖气不热", status, "已联系过", "李师傅", "PASTE", "原始文本",
            1_700_000_001_000L, 1_700_000_002_000L, if (deletedAt != null) 1_700_000_003_000L else null,
            deletedAt, rev, "dev-old", "SYNCED"
        )
        if (version >= 3) {
            cols += "syncedSnapshot"
            vals += snapshotV3
        }
        if (version >= 6) {
            cols.add("visitAt"); cols.add("resultType"); cols.add("resultNote")
            vals.add(null); vals.add(null); vals.add("")
        }
        db.execSQL(
            "INSERT INTO tickets(${cols.joinToString(",")}) VALUES(${cols.joinToString(",") { "?" }})",
            vals.toTypedArray()
        )
    }

    private fun insertHistory(
        db: SupportSQLiteDatabase, version: Int, id: String, ticketId: String,
        action: String, detail: String, createdAt: Long
    ) {
        val cols = mutableListOf(
            "id", "ticketId", "action", "detail", "fieldName", "before", "after",
            "deviceId", "createdAt"
        )
        val vals = mutableListOf<Any?>(
            id, ticketId, action, detail, "owner", "旧业主", "新业主", "dev-old", createdAt
        )
        if (version >= 4) {
            cols += "operator"
            vals += "老操作人"
        }
        if (version >= 5) {
            cols += "synced"
            vals += 1
        }
        db.execSQL(
            "INSERT INTO ticket_history(${cols.joinToString(",")}) VALUES(${cols.joinToString(",") { "?" }})",
            vals.toTypedArray()
        )
    }

    @Test
    fun `每个历史版本迁移到6后数据完整`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (version in 1..5) {
            val name = "migration-full-v$version-${System.nanoTime()}.db"
            try {
                val db = helper.createDatabase(name, version)
                val originalStatus = if (version == 1) "已联系" else "未完成"
                insertTicket(db, version, "mig-active", "迁移小区A", originalStatus, null, rev = 5)
                insertTicket(db, version, "mig-deleted", "迁移小区B", "已完成", 1_700_000_999_000L, rev = 7)
                insertHistory(db, version, "h1", "mig-active", "EDIT", "修改业主", 1_700_000_003_000L)
                insertHistory(db, version, "h2", "mig-deleted", "DELETE", "删除工单", 1_700_000_004_000L)
                db.close()

                val migrated = helper.runMigrationsAndValidate(name, 6, true, *allMigrations)
                migrated.query("SELECT * FROM tickets WHERE id=?", arrayOf("mig-active")).use { c ->
                    assertTrue("v$version active ticket exists", c.moveToFirst())
                    assertEquals("v$version status", "未完成", c.getString(c.getColumnIndexOrThrow("status")))
                    assertEquals("v$version community", "迁移小区A", c.getString(c.getColumnIndexOrThrow("community")))
                    assertEquals("v$version owner", "张业主", c.getString(c.getColumnIndexOrThrow("owner")))
                    assertEquals("v$version phone", "13800000001", c.getString(c.getColumnIndexOrThrow("phone")))
                    assertEquals("v$version content", "暖气不热", c.getString(c.getColumnIndexOrThrow("content")))
                    assertEquals("v$version rev", 5, c.getInt(c.getColumnIndexOrThrow("rev")))
                    assertEquals("v$version deviceId", "dev-old", c.getString(c.getColumnIndexOrThrow("deviceId")))
                    assertEquals("v$version syncState", "SYNCED", c.getString(c.getColumnIndexOrThrow("syncState")))
                    assertTrue("v$version deletedAt null", c.isNull(c.getColumnIndexOrThrow("deletedAt")))
                    assertEquals("v$version createdAt", 1_700_000_001_000L, c.getLong(c.getColumnIndexOrThrow("createdAt")))
                    assertEquals("v$version updatedAt", 1_700_000_002_000L, c.getLong(c.getColumnIndexOrThrow("updatedAt")))
                    assertTrue("v$version completedAt null", c.isNull(c.getColumnIndexOrThrow("completedAt")))
                    assertEquals("v$version syncedSnapshot preserved/default", if (version >= 3) snapshotV3 else "", c.getString(c.getColumnIndexOrThrow("syncedSnapshot")))
                    assertTrue("v$version visitAt null", c.isNull(c.getColumnIndexOrThrow("visitAt")))
                    assertTrue("v$version resultType null", c.isNull(c.getColumnIndexOrThrow("resultType")))
                    assertEquals("v$version resultNote default", "", c.getString(c.getColumnIndexOrThrow("resultNote")))
                }
                migrated.query("SELECT * FROM tickets WHERE id=?", arrayOf("mig-deleted")).use { c ->
                    assertTrue("v$version deleted ticket exists", c.moveToFirst())
                    assertEquals("v$version deleted status", "已完成", c.getString(c.getColumnIndexOrThrow("status")))
                    assertEquals("v$version deletedAt", 1_700_000_999_000L, c.getLong(c.getColumnIndexOrThrow("deletedAt")))
                    assertEquals("v$version deleted rev", 7, c.getInt(c.getColumnIndexOrThrow("rev")))
                    assertEquals("v$version deleted completedAt", 1_700_000_003_000L, c.getLong(c.getColumnIndexOrThrow("completedAt")))
                    assertEquals("v$version deleted snapshot", if (version >= 3) snapshotV3 else "", c.getString(c.getColumnIndexOrThrow("syncedSnapshot")))
                }
                migrated.query("SELECT * FROM ticket_history WHERE id=?", arrayOf("h1")).use { c ->
                    assertTrue("v$version history exists", c.moveToFirst())
                    assertEquals("v$version history action", "EDIT", c.getString(c.getColumnIndexOrThrow("action")))
                    assertEquals("v$version history detail", "修改业主", c.getString(c.getColumnIndexOrThrow("detail")))
                    assertEquals("v$version history before", "旧业主", c.getString(c.getColumnIndexOrThrow("before")))
                    assertEquals("v$version history after", "新业主", c.getString(c.getColumnIndexOrThrow("after")))
                    assertEquals("v$version history createdAt", 1_700_000_003_000L, c.getLong(c.getColumnIndexOrThrow("createdAt")))
                    assertEquals("v$version history operator preserved/default", if (version >= 4) "老操作人" else "", c.getString(c.getColumnIndexOrThrow("operator")))
                    assertEquals("v$version history synced preserved/default", if (version >= 5) 1 else 0, c.getInt(c.getColumnIndexOrThrow("synced")))
                }
                migrated.query("SELECT * FROM ticket_history WHERE id=?", arrayOf("h2")).use { c ->
                    assertTrue(c.moveToFirst())
                    assertEquals("v$version h2 operator", if (version >= 4) "老操作人" else "", c.getString(c.getColumnIndexOrThrow("operator")))
                }
                migrated.close()
            } finally {
                context.deleteDatabase(name)
            }
        }
    }

    @Test
    fun `v1到6完整链迁移后Room可打开并通过DAO读取`() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val name = "migration-room-open-${System.nanoTime()}.db"
        try {
            val db = helper.createDatabase(name, 1)
            insertTicket(db, 1, "room-open", "链式迁移", "已联系", null, rev = 2)
            insertHistory(db, 1, "rh1", "room-open", "EDIT", "链式历史", 1_700_000_005_000L)
            db.close()

            helper.runMigrationsAndValidate(name, 6, true, *allMigrations).close()

            val room = Room.databaseBuilder(context, AppDatabase::class.java, name)
                .addMigrations(*allMigrations)
                .allowMainThreadQueries()
                .build()
            try {
                val ticket = runBlocking { room.ticketDao().findById("room-open") }
                assertTrue("Room 读到迁移后的工单", ticket != null)
                assertEquals("未完成", ticket!!.status.label)
                assertEquals("链式迁移", ticket.community)
                assertEquals(2, ticket.rev)
                assertEquals("", ticket.syncedSnapshot)
                assertNull(ticket.deletedAt)
                assertNull(ticket.visitAt)
                assertNull(ticket.resultType)
                assertEquals("", ticket.resultNote)
                val history = runBlocking { room.historyDao().findAll() }.filter { it.ticketId == "room-open" }
                assertEquals(1, history.size)
                assertEquals("", history[0].operator)
                assertEquals(false, history[0].synced)
            } finally {
                room.close()
            }
        } finally {
            context.deleteDatabase(name)
        }
    }
}
