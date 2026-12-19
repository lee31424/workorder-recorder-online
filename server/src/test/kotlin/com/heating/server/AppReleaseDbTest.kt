package com.heating.server

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 更新中心元数据 / 发布 / 撤回 的真实 SQLite 测试。 */
class AppReleaseDbTest {

    private fun newDb(): Pair<Db, String> {
        val path = Files.createTempDirectory("heating-release-test").resolve("sync.db").toString()
        return Db(path) to path
    }

    private fun insert(
        db: Db,
        code: Int,
        name: String = "2.0.$code",
        notes: String = "更新说明",
        mandatory: Boolean = false,
        sha: String = "a".repeat(64),
        size: Long = 1024L * 1024,
        now: Long = 1_700_000_000_000L + code
    ): Boolean = db.insertAppRelease(code, name, notes, "app-$code.apk", sha, size, mandatory, now)

    @Test
    fun `上传记录为空时没有已发布版本`() {
        val (db, _) = newDb()
        assertNull(db.publishedAppRelease())
        assertTrue(db.appReleases().isEmpty())
        assertEquals(0, db.maxAppVersionCode())
    }

    @Test
    fun `插入草稿后字段完整且重复 versionCode 不能覆盖`() {
        val (db, _) = newDb()
        assertTrue(insert(db, 22, name = "2.0.0", notes = "首个更新中心版本", mandatory = true))
        val row = db.appRelease(22)!!
        assertEquals("2.0.0", row.versionName)
        assertEquals("首个更新中心版本", row.notes)
        assertEquals("a".repeat(64), row.sha256)
        assertEquals(1024L * 1024, row.size)
        assertTrue(row.mandatory)
        assertEquals("draft", row.status)
        assertNull(row.publishedAt)
        assertNull(db.publishedAppRelease())

        // 同 versionCode 再插入：拒绝，原记录/字段不变
        assertFalse(insert(db, 22, name = "覆盖尝试", notes = "恶意", mandatory = false, sha = "b".repeat(64)))
        val again = db.appRelease(22)!!
        assertEquals("2.0.0", again.versionName)
        assertEquals("首个更新中心版本", again.notes)
        assertEquals("a".repeat(64), again.sha256)
        assertEquals(1, db.appReleases().size)
    }

    @Test
    fun `发布新版本会自动撤回之前的已发布版本 同一时刻只有一个`() {
        val (db, _) = newDb()
        assertTrue(insert(db, 22))
        assertTrue(insert(db, 23))
        assertTrue(db.publishAppRelease(22, 1_000L))
        val first = db.publishedAppRelease()!!
        assertEquals(22, first.versionCode)
        assertEquals(1_000L, first.publishedAt)

        assertTrue(db.publishAppRelease(23, 2_000L))
        val second = db.publishedAppRelease()!!
        assertEquals(23, second.versionCode)
        assertEquals(2_000L, second.publishedAt)
        val old = db.appRelease(22)!!
        assertEquals("withdrawn", old.status)
        assertEquals(2_000L, old.withdrawnAt)
        assertEquals(1000L, old.publishedAt) // 历史发布时间保留
        assertEquals(1, db.appReleases().count { it.status == "published" })
    }

    @Test
    fun `撤回后不再有已发布版本 重新发布可用`() {
        val (db, _) = newDb()
        assertTrue(insert(db, 22))
        assertTrue(db.publishAppRelease(22, 1_000L))
        assertTrue(db.withdrawAppRelease(22, 3_000L))
        assertNull(db.publishedAppRelease())
        val w = db.appRelease(22)!!
        assertEquals("withdrawn", w.status)
        assertEquals(3_000L, w.withdrawnAt)
        assertFalse(db.withdrawAppRelease(22, 4_000L)) // 已撤回不能再撤回

        assertTrue(db.publishAppRelease(22, 5_000L))
        assertEquals("published", db.appRelease(22)!!.status)
        assertEquals(5_000L, db.appRelease(22)!!.publishedAt)
        assertNull(db.appRelease(22)!!.withdrawnAt)
    }

    @Test
    fun `发布不存在或已发布的版本返回 false 且不影响当前发布`() {
        val (db, _) = newDb()
        assertTrue(insert(db, 22))
        assertFalse(db.publishAppRelease(99, 1_000L))
        assertTrue(db.publishAppRelease(22, 1_000L))
        // 再次发布同一版本不改变 published_at
        assertFalse(db.publishAppRelease(22, 2_000L))
        assertEquals(1_000L, db.publishedAppRelease()!!.publishedAt)
    }

    @Test
    fun `版本号必须严格递增 最大版本号来自全部记录`() {
        val (db, _) = newDb()
        assertTrue(insert(db, 21))
        assertEquals(21, db.maxAppVersionCode())
        assertTrue(insert(db, 25))
        assertEquals(25, db.maxAppVersionCode())
        assertFalse(insert(db, 25))
        assertEquals(25, db.maxAppVersionCode())
    }

    @Test
    fun `发布过程中的失败整体回滚 之前发布的版本保持原状`() {
        val (db, path) = newDb()
        assertTrue(insert(db, 22))
        assertTrue(insert(db, 23))
        assertTrue(db.publishAppRelease(22, 1_000L))
        // 让把 22 改成 withdrawn 的 UPDATE 失败（触发 publish 事务里第一条 UPDATE）
        java.sql.DriverManager.getConnection("jdbc:sqlite:$path").use { c ->
            c.createStatement().use { st ->
                st.execute("CREATE TRIGGER fail_withdraw BEFORE UPDATE ON app_releases WHEN OLD.version_code=22 AND NEW.status='withdrawn' BEGIN SELECT RAISE(ABORT,'boom'); END")
            }
        }
        val failed = runCatching { db.publishAppRelease(23, 2_000L) }
        assertTrue(failed.isFailure)
        val still = db.publishedAppRelease()
        assertNotNull(still)
        assertEquals(22, still.versionCode) // 22 仍发布
        assertEquals("draft", db.appRelease(23)!!.status) // 23 未变成 published
        assertEquals(1, db.appReleases().count { it.status == "published" })
    }
}
