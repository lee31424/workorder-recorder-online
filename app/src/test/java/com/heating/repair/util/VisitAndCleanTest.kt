package com.heating.repair.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class TextCleanTest {

    @Test
    fun `备注清除空白换行`() {
        val raw = "  业主白天不在家\n\n\n晚上7点后再联系  \n"
        assertEquals("业主白天不在家\n晚上7点后再联系", TextClean.note(raw))
    }

    @Test
    fun `行内连续空格压成一个`() {
        assertEquals("A B C", TextClean.note("A    B\t\tC"))
    }

    @Test
    fun `全空内容返回空串`() {
        assertEquals("", TextClean.note("   \n\n  \t "))
    }

    @Test
    fun `单行展示把换行变空格`() {
        assertEquals("第一行 第二行", TextClean.singleLine("第一行\n第二行"))
    }

    @Test
    fun `trimOnly 只去首尾空白`() {
        assertEquals("a\n\nb", TextClean.trimOnly("  a\n\nb  "))
    }
}

class VisitTimeTest {

    private fun today(hour: Int, minute: Int): Long {
        val c = Calendar.getInstance()
        c.set(Calendar.HOUR_OF_DAY, hour)
        c.set(Calendar.MINUTE, minute)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    @Test
    fun `今天显示今天`() {
        val now = today(10, 0)
        assertEquals("今天 14:30", VisitTime.label(today(14, 30), now))
    }

    @Test
    fun `明天显示明天并保留时分`() {
        val now = today(10, 0)
        val tomorrow = VisitTime.resolve(1, 14, 30, now)
        assertEquals("明天 14:30", VisitTime.label(tomorrow, now))
    }

    @Test
    fun `后天显示后天`() {
        val now = today(10, 0)
        val after = VisitTime.resolve(2, 9, 5, now)
        assertEquals("后天 09:05", VisitTime.label(after, now))
    }

    @Test
    fun `跨日之后原来的明天变成今天`() {
        val now = today(10, 0)
        val tomorrow = VisitTime.resolve(1, 14, 30, now)
        // 假设已经到了第二天
        val nextDay = VisitTime.resolve(1, 10, 0, now)
        assertEquals("今天 14:30", VisitTime.label(tomorrow, nextDay))
    }

    @Test
    fun `早于今天标记为已过期`() {
        val now = today(10, 0)
        val yesterday = VisitTime.resolve(-1, 14, 30, now)
        assertTrue(VisitTime.isExpired(yesterday, now))
        assertTrue(VisitTime.label(yesterday, now).contains("已过期"))
    }

    @Test
    fun `未填写返回空串且不算过期`() {
        assertEquals("", VisitTime.label(null))
        assertFalse(VisitTime.isExpired(null))
    }
}
