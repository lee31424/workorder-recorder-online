package com.heating.repair.ui.nav

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardImportTest {

    private val repairText = """
        红玉小区18号楼1单元102
        餐厅暖气片冰凉
        孟  13800000102
    """.trimIndent()

    // ---------------- looksLikeRepairInfo ----------------

    @Test
    fun `标准报修文本应触发自动导入`() {
        assertTrue(looksLikeRepairInfo(repairText))
    }

    @Test
    fun `只有电话也算报修信息`() {
        assertTrue(looksLikeRepairInfo("13800000000"))
    }

    @Test
    fun `普通聊天内容不触发`() {
        assertFalse(looksLikeRepairInfo("今天下午开会，记得带电脑"))
    }

    @Test
    fun `空内容不触发`() {
        assertFalse(looksLikeRepairInfo(""))
        assertFalse(looksLikeRepairInfo("   "))
    }

    @Test
    fun `超长文本不触发`() {
        val long = "红玉小区18号楼1单元102 暖气不热 13800000000\n".repeat(200)
        assertFalse(looksLikeRepairInfo(long))
    }

    @Test
    fun `超过五条不自动弹窗`() {
        val many = (1..7).joinToString("\n\n") { i ->
            "学府世家${i}号楼1单元101\n暖气不热\n1380000000$i"
        }
        assertFalse(looksLikeRepairInfo(many))
    }

    // ---------------- shouldShowImport ----------------

    @Test
    fun `第一次读到报修文本应弹出`() {
        assertTrue(shouldShowImport(repairText, lastReadText = null))
    }

    @Test
    fun `与上次读取相同则不弹`() {
        assertFalse(shouldShowImport(repairText, lastReadText = repairText))
    }

    @Test
    fun `内容变了且符合格式则弹出`() {
        val changed = repairText.replace("13800000102", "13800000199")
        assertTrue(shouldShowImport(changed, lastReadText = repairText))
    }

    @Test
    fun `内容变了但不是报修信息则不弹`() {
        assertFalse(shouldShowImport("晚上一起吃饭吗", lastReadText = repairText))
    }

    @Test
    fun `空剪贴板不弹`() {
        assertFalse(shouldShowImport(null, lastReadText = null))
        assertFalse(shouldShowImport("", lastReadText = null))
        assertFalse(shouldShowImport("   ", lastReadText = null))
    }

    @Test
    fun `上次记录为空字符串时仍按新内容处理`() {
        assertTrue(shouldShowImport(repairText, lastReadText = ""))
    }

    // ---------------- isBareSinglePhone / 纯号码不弹 ----------------

    @Test
    fun `纯11位手机号判定为单纯号码`() {
        assertTrue(isBareSinglePhone("13800000000"))
    }

    @Test
    fun `带分隔符的手机号也判定为单纯号码`() {
        assertTrue(isBareSinglePhone("138-0000-0000"))
        assertTrue(isBareSinglePhone("138 0000 0000"))
        assertTrue(isBareSinglePhone("+86 13800000000"))
    }

    @Test
    fun `姓名加号码判定为单纯号码`() {
        assertTrue(isBareSinglePhone("张三 13800000000"))
        assertTrue(isBareSinglePhone("张三13800000000"))
    }

    @Test
    fun `带地址的号码不是单纯号码`() {
        assertFalse(isBareSinglePhone("红玉小区18号楼102 13800000000"))
        assertFalse(isBareSinglePhone(repairText))
    }

    @Test
    fun `纯号码不自动弹窗`() {
        assertFalse(shouldShowImport("13800000000", lastReadText = null))
        assertFalse(shouldShowImport("138-0000-0000", lastReadText = "别的"))
        assertFalse(shouldShowImport("李四 13900000001", lastReadText = null))
    }

    @Test
    fun `号码加地址仍然弹窗`() {
        assertTrue(shouldShowImport("红玉小区18号楼102 13800000000", lastReadText = null))
    }
}
