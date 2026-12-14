package com.heating.repair.ui.nav

import com.heating.repair.parse.TicketParser

/**
 * 剪贴板内容是否像一条报修信息。
 * 条件故意保守：能解析出 1~5 条，且至少带电话或楼栋，避免误弹确认页。
 */
internal fun looksLikeRepairInfo(text: String): Boolean {
    if (text.length > 4_000) return false
    val report = runCatching { TicketParser().parse(text) }.getOrNull() ?: return false
    if (report.tickets.isEmpty() || report.tickets.size > 5) return false
    return report.tickets.any { it.phone.isNotBlank() || it.building.isNotBlank() }
}

/**
 * 是否为「单纯一个电话号码」。
 *
 * 判定：去掉号码、分隔符后，剩下的只有空或最多 4 个汉字（姓名）。
 * 例如 `13800000000`、`138-0000-0000`、`张三 13800000000` 都算。
 * 这类内容没有地址，建不出有效工单，不该自动弹窗打扰。
 */
internal fun isBareSinglePhone(text: String): Boolean {
    val trimmed = text.trim()
    if (trimmed.isEmpty()) return false

    val digits = trimmed.filter { it.isDigit() }
    // 7~13 位：兼容座机（7-8 位）、手机（11 位）、带国际区号（+86 后共 13 位）
    if (digits.length !in 7..13) return false

    val separators = " -－()（）+·.,，。:：;；/\\\n\r\t"
    val rest = trimmed
        .filterNot { it.isDigit() }
        .filterNot { it in separators }
        .trim()

    if (rest.isEmpty()) return true
    // 只允许残留姓名（最多 4 个汉字）
    return rest.length <= 4 && rest.all { it in '\u4e00'..'\u9fa5' }
}

/**
 * 是否应该因为剪贴板内容而自动弹出确认页。
 *
 * 三个条件缺一不可：
 * 1. 内容符合报修信息格式；
 * 2. 和「上一次读取到的剪贴板内容」不一致（避免同一段文本反复弹窗）；
 * 3. 不是单纯一个电话号码。
 */
internal fun shouldShowImport(clipText: String?, lastReadText: String?): Boolean {
    if (clipText.isNullOrBlank()) return false
    if (clipText == lastReadText) return false
    if (isBareSinglePhone(clipText)) return false
    return looksLikeRepairInfo(clipText)
}
