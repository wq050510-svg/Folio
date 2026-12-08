package com.personal.folio.data.network

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.Inet6Address
import java.net.InetAddress

object UrlSafetyValidator {
    private val schemePrefixRegex = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:.*")

    fun parseHttpUrlOrNull(rawUrl: String?): HttpUrl? {
        if (rawUrl.isNullOrBlank()) return null
        val trimmed = rawUrl.trim()
        val parsed = trimmed.toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null
        if (parsed.host.isBlank()) return null
        return parsed
    }

    fun isSafeHttpUrl(rawUrl: String?): Boolean = parseHttpUrlOrNull(rawUrl) != null

    fun requireSafeHttpUrl(rawUrl: String?, label: String = "链接"): HttpUrl {
        return parseHttpUrlOrNull(rawUrl)
            ?: throw IllegalArgumentException("无效或不受支持的$label（仅允许 http / https 协议）")
    }

    fun normalizeUserHttpUrl(rawInput: String): String {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) throw IllegalArgumentException("请输入有效的网址")
        val candidate = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else if (schemePrefixRegex.matches(trimmed)) {
            throw IllegalArgumentException("不支持该协议，仅允许 http / https 网址")
        } else {
            "https://$trimmed"
        }
        return requireSafeHttpUrl(candidate, "网址").toString()
    }

    fun requireSafeAiBaseUrl(baseUrl: String): HttpUrl {
        val parsed = requireSafeHttpUrl(baseUrl, "AI Base URL")
        if (parsed.scheme == "http" && !isLocalOrPrivateHost(parsed.host)) {
            throw IllegalArgumentException(
                "为保护 API Key 安全，公网 AI 接口必须使用 HTTPS（仅 localhost / 127.0.0.1 / ::1 或局域网地址允许 HTTP）"
            )
        }
        return parsed
    }

    fun isLoopbackHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val normalized = normalizeHostLiteral(host)
        if (normalized == "localhost" || normalized == "::1" || normalized == "0:0:0:0:0:0:0:1") {
            return true
        }
        val ipv4 = parseIpv4Bytes(normalized)
        if (ipv4 != null && (ipv4[0].toInt() and 0xFF) == 127) {
            return true
        }
        if (isIpv6Literal(normalized)) {
            val addr = runCatching { InetAddress.getByName(normalized) }.getOrNull()
            if (addr != null && addr.isLoopbackAddress) return true
        }
        return false
    }

    fun isLocalOrPrivateHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        if (isLoopbackHost(host)) return true
        val normalized = normalizeHostLiteral(host)
        if (normalized.endsWith(".local") || normalized.endsWith(".lan")) return true
        val ipv4 = parseIpv4Bytes(normalized)
        if (ipv4 != null) {
            val b0 = ipv4[0].toInt() and 0xFF
            val b1 = ipv4[1].toInt() and 0xFF
            return b0 == 10 ||
                b0 == 127 ||
                (b0 == 172 && b1 in 16..31) ||
                (b0 == 192 && b1 == 168) ||
                (b0 == 169 && b1 == 254)
        }
        if (isIpv6Literal(normalized)) {
            val addr = runCatching { InetAddress.getByName(normalized) }.getOrNull()
            if (addr != null) {
                val firstByte = addr.address.firstOrNull()?.toInt()?.and(0xFF) ?: 0
                val isUniqueLocal = (firstByte and 0xFE) == 0xFC // fc00::/7
                return addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress || isUniqueLocal
            }
        }
        return false
    }

    fun isIpAddress(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val normalized = normalizeHostLiteral(host)
        return parseIpv4Bytes(normalized) != null || isIpv6Literal(normalized)
    }

    private fun normalizeHostLiteral(host: String): String =
        host.trim().removePrefix("[").removeSuffix("]").lowercase()

    private fun parseIpv4Bytes(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val bytes = ByteArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return null
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            bytes[i] = value.toByte()
        }
        return bytes
    }

    private fun isIpv6Literal(host: String): Boolean {
        if (!host.contains(':')) return false
        val withoutZone = host.substringBefore('%')
        if (withoutZone.isEmpty()) return false
        val validChars = withoutZone.all { ch ->
            ch in '0'..'9' || ch in 'a'..'f' || ch in 'A'..'F' || ch == ':' || ch == '.'
        }
        if (!validChars) return false
        return runCatching { InetAddress.getByName(withoutZone) is Inet6Address }.getOrDefault(false)
    }
}
