package com.heating.repair.data.sync

/**
 * 字段级三方合并（纯函数，便于单测）。
 *
 * 非删除字段沿用既有规则：两边相同 → 相同；我未改 → 服务端；服务端未改 → 我的；
 * 两边都改 → 本地优先（冲突由 SyncEngine 计数并提示）。
 *
 * deletedAt（墓碑）采用「删除优先」：
 * - 服务端新增删除（base 未删、服务端已删）→ 服务端墓碑优先于本地字段编辑；
 * - 仅本地删除 → 保留本地删除时间；
 * - base 已删、服务端未改、本地恢复 → 允许恢复；
 * - base 已删、服务端已恢复 → 以服务端恢复为准；
 * - 双方都新删除 → 保留服务端的原始删除时间，不用本地重新删除的时间覆盖。
 */
internal object SyncMerge {

    val FIELDS = listOf(
        "community", "building", "unit", "room", "owner", "phone", "phone2",
        "content", "status", "contactNote", "assignee",
        "visitAt", "resultType", "resultNote",
        "deletedAt"
    )

    fun merge(
        base: Map<String, String>,
        mine: Map<String, String>,
        server: Map<String, String>
    ): Map<String, String> {
        val result = mutableMapOf<String, String>()
        for (field in FIELDS) {
            val b = base[field]
            val m = mine[field].orEmpty()
            val s = server[field].orEmpty()
            result[field] = if (field == "deletedAt") {
                mergeDeletedAt(b, m, s)
            } else {
                when {
                    m == s -> m                       // 两边一样
                    m == b -> s                       // 我没改 → 用服务器
                    s == b -> m                       // 服务器没改 → 用我的
                    else -> m                         // 两边都改 → 本地优先（并保留冲突计数）
                }
            }
        }
        return result
    }

    private fun mergeDeletedAt(base: String?, mine: String, server: String): String = when {
        server == mine -> server
        // base 未删除、服务端新删除：墓碑优先于任何本地编辑
        base.isNullOrEmpty() && server.isNotEmpty() -> server
        // 服务端未改、本地改了删除状态（含恢复）→ 用本地
        (base ?: "") == server && mine != (base ?: "") -> mine
        // 本地未改 → 用服务端
        mine == (base ?: "") -> server
        // 双方都改成删除：保留服务端的原始删除时间
        server.isNotEmpty() -> server
        else -> mine
    }
}
