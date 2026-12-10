package com.heating.repair.data.sync

import org.junit.Assert.assertEquals
import org.junit.Test

class UrlNormalizerTest {

    @Test
    fun `只写 IP 时自动补 18080`() {
        assertEquals("http://192.168.1.10:18080", normalizeSyncUrl("192.168.1.10"))
    }

    @Test
    fun `带端口时保持原样`() {
        assertEquals("http://192.168.1.10:18080", normalizeSyncUrl("192.168.1.10:18080"))
    }

    @Test
    fun `显式 http 无端口时补 18080`() {
        assertEquals("http://nas.local:18080", normalizeSyncUrl("http://nas.local"))
    }

    @Test
    fun `https 无端口保持 443`() {
        assertEquals("https://nas.example.com", normalizeSyncUrl("https://nas.example.com"))
    }

    @Test
    fun `https 带端口保持原样`() {
        assertEquals("https://nas.example.com:8443", normalizeSyncUrl("https://nas.example.com:8443/"))
    }

    @Test
    fun `去掉尾部斜杠`() {
        assertEquals("http://192.168.1.10:18080", normalizeSyncUrl("192.168.1.10:18080/"))
    }

    @Test
    fun `带路径时保留路径`() {
        assertEquals("http://192.168.1.10:18080/sync", normalizeSyncUrl("192.168.1.10:18080/sync"))
    }

    @Test
    fun `空字符串原样返回`() {
        assertEquals("", normalizeSyncUrl("   "))
    }

    @Test
    fun `去掉首尾空白`() {
        assertEquals("http://192.168.1.10:18080", normalizeSyncUrl("  192.168.1.10  "))
    }
}
