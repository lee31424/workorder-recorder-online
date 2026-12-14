package com.heating.repair.util

import java.util.Calendar

/**
 * 上门时间：库里存绝对时间戳（方案乙），显示时按「今天/明天/后天」相对当前日期换算。
 * 跨日天然正确，不需要每日滚动任务。
 */
object VisitTime {

    /** 把「今天/明天/后天 + 时分」解析成绝对时间戳 */
    fun resolve(dayOffset: Int, hour: Int, minute: Int, now: Long = System.currentTimeMillis()): Long {
        val calendar = Calendar.getInstance().apply {
            timeInMillis = now
            add(Calendar.DAY_OF_YEAR, dayOffset)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return calendar.timeInMillis
    }

    /** 距今天的天数差：0=今天，1=明天，-1=昨天 */
    fun dayOffset(timestamp: Long, now: Long = System.currentTimeMillis()): Int {
        val target = Calendar.getInstance().apply { timeInMillis = timestamp }
        val today = Calendar.getInstance().apply { timeInMillis = now }
        return calendarDayDiff(today, target)
    }

    private fun calendarDayDiff(from: Calendar, to: Calendar): Int {
        val a = Calendar.getInstance().apply {
            timeInMillis = from.timeInMillis
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val b = Calendar.getInstance().apply {
            timeInMillis = to.timeInMillis
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        val diff = (b.timeInMillis - a.timeInMillis) / (24L * 60 * 60 * 1000)
        return diff.toInt()
    }

    /**
     * 显示文案：
     * 今天/明天/后天 → 「今天 14:30」
     * 其他 → 「12-13 14:30」
     */
    fun label(timestamp: Long?, now: Long = System.currentTimeMillis()): String {
        if (timestamp == null || timestamp <= 0L) return ""
        val clock = clockText(timestamp)
        return when (val offset = dayOffset(timestamp, now)) {
            0 -> "今天 $clock"
            1 -> "明天 $clock"
            2 -> "后天 $clock"
            else -> {
                val c = Calendar.getInstance().apply { timeInMillis = timestamp }
                val month = c.get(Calendar.MONTH) + 1
                val day = c.get(Calendar.DAY_OF_MONTH)
                val prefix = String.format("%02d-%02d", month, day)
                if (offset < 0) "$prefix $clock（已过期）" else "$prefix $clock"
            }
        }
    }

    fun clockText(timestamp: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = timestamp }
        return String.format("%02d:%02d", c.get(Calendar.HOUR_OF_DAY), c.get(Calendar.MINUTE))
    }

    /** 是否已过期（上门日期早于今天） */
    fun isExpired(timestamp: Long?, now: Long = System.currentTimeMillis()): Boolean {
        if (timestamp == null || timestamp <= 0L) return false
        return dayOffset(timestamp, now) < 0
    }

    /** 取时间戳对应的「时」「分」，用于详情页回填选择器 */
    fun hourOf(timestamp: Long): Int =
        Calendar.getInstance().apply { timeInMillis = timestamp }.get(Calendar.HOUR_OF_DAY)

    fun minuteOf(timestamp: Long): Int =
        Calendar.getInstance().apply { timeInMillis = timestamp }.get(Calendar.MINUTE)
}
