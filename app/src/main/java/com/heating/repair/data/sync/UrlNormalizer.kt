package com.heating.repair.data.sync

/**
 * 把用户输入的地址规范化成可请求的 URL。
 *
 * 规则：
 * - 没写 scheme → 按 http 处理
 * - http 且没写端口 → 补 NAS 同步服务的默认端口 18080
 * - https 且没写端口 → 保持 443（公网反代场景）
 * - 已经写了端口 → 原样保留
 */
internal fun normalizeSyncUrl(raw: String, defaultPort: Int = 18080): String {
    val trimmed = raw.trim().trimEnd('/')
    if (trimmed.isEmpty()) return trimmed

    val hasScheme = trimmed.startsWith("http://") || trimmed.startsWith("https://")
    val scheme = when {
        trimmed.startsWith("https://") -> "https"
        else -> "http"
    }
    val rest = if (hasScheme) trimmed.substringAfter("://") else trimmed
    if (rest.isEmpty()) return trimmed

    // 主机部分可能带端口；IPv6 暂不支持（家用 NAS 基本是 IPv4/域名）
    val hostPart = rest.substringBefore('/')
    val hasPort = hostPart.count { it == ':' } == 1

    val withPort = when {
        hasPort -> hostPart
        scheme == "https" -> hostPart          // 443 默认，交给系统
        else -> "$hostPart:$defaultPort"
    }

    val tail = rest.removePrefix(hostPart)
    return "$scheme://$withPort$tail"
}
