package com.heating.repair.data.sync

import org.junit.Assert.assertEquals
import org.junit.Test

/** 墓碑优先的三方合并规则（纯函数）。 */
class SyncMergeTest {

    private val base = mapOf(
        "community" to "小区", "building" to "", "unit" to "", "room" to "", "owner" to "业主",
        "phone" to "", "phone2" to "", "content" to "报修内容", "status" to "未完成",
        "contactNote" to "", "assignee" to "", "visitAt" to "", "resultType" to "",
        "resultNote" to "", "deletedAt" to ""
    )

    private fun mine(deleteAt: String = "", owner: String = "业主", content: String = "报修内容"): Map<String, String> =
        base + mapOf("deletedAt" to deleteAt, "owner" to owner, "content" to content)

    @Test
    fun `服务端新增删除时墓碑优先于本地编辑`() {
        val server = base + mapOf("deletedAt" to "1700000000111", "owner" to "业主")
        val merged = SyncMerge.merge(base, mine(owner = "本地改的"), server)
        assertEquals("1700000000111", merged["deletedAt"])
        assertEquals("本地改的", merged["owner"]) // 其它字段仍按字段级合并（本地改动不丢）
    }

    @Test
    fun `仅本地删除时保留本地删除时间`() {
        val merged = SyncMerge.merge(base, mine(deleteAt = "222"), base)
        assertEquals("222", merged["deletedAt"])
    }

    @Test
    fun `base 已删除 服务端未改 本地恢复时允许恢复`() {
        val deletedBase = base + ("deletedAt" to "111")
        val server = base + ("deletedAt" to "111")
        val local = base + ("deletedAt" to "")
        assertEquals("", SyncMerge.merge(deletedBase, local, server)["deletedAt"])
    }

    @Test
    fun `base 已删除 服务端已恢复时以服务端恢复为准`() {
        val deletedBase = base + ("deletedAt" to "111")
        val server = base + ("deletedAt" to "")
        val local = base + ("deletedAt" to "111")
        assertEquals("", SyncMerge.merge(deletedBase, local, server)["deletedAt"])
    }

    @Test
    fun `双方都新删除时保留服务端原始删除时间`() {
        val server = base + ("deletedAt" to "111")
        val local = base + ("deletedAt" to "222")
        assertEquals("111", SyncMerge.merge(base, local, server)["deletedAt"])
    }

    @Test
    fun `非删除字段保持原三方合并规则`() {
        val serverOnly = base + mapOf("owner" to "服务器改", "content" to "报修内容")
        val merged = SyncMerge.merge(base, base + mapOf("owner" to "我也改了"), serverOnly)
        assertEquals("我也改了", merged["owner"]) // 双方都改 → 本地优先（原规则）

        val serverChangedOwner = base + mapOf("owner" to "服务器改")
        val merged2 = SyncMerge.merge(base, base, serverChangedOwner)
        assertEquals("服务器改", merged2["owner"])

        val merged3 = SyncMerge.merge(base, base + mapOf("owner" to "本地改"), base)
        assertEquals("本地改", merged3["owner"])
    }
}
