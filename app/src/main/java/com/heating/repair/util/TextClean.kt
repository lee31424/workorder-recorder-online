package com.heating.repair.util

/**
 * 文本清洗：备注 / 处理结果入库前调用。
 *
 * 规则：
 * - 每行去首尾空白
 * - 丢弃空行（连续空白换行被清除）
 * - 行内连续空格压成一个
 * - 整体去首尾空白
 */
object TextClean {

    private val BLANKS = Regex("[ \\t\\u3000]+")

    fun note(raw: String): String {
        if (raw.isBlank()) return ""
        return raw
            .replace("\r\n", "\n")
            .replace('\r', '\n')
            .lines()
            .map { it.replace(BLANKS, " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
            .trim()
    }

    /** 卡片单行展示：换行变空格 */
    fun singleLine(raw: String): String =
        note(raw).replace('\n', ' ')

    /** 只去首尾空白，用于故障描述等不想改动原文的字段 */
    fun trimOnly(raw: String): String = raw.trim()
}
