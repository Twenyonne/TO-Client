@file:OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)

package dev.cluvex.zedsecure.core

import dev.cluvex.zedsecure.domain.config.ConfigParser
import dev.cluvex.zedsecure.domain.config.Protocol
import dev.cluvex.zedsecure.domain.config.ServerConfig
import kotlin.io.encoding.Base64

internal data class WireguardTelemetry(
    val rxBytes: Long = 0L,
    val txBytes: Long = 0L,
    val lastHandshakeEpochMillis: Long? = null,
    val endpoint: String? = null,
)

internal object AmneziaWgConfig {
    private val HEX_64 = Regex("^[0-9a-fA-F]{64}$")
    private val IPV4_LITERAL = Regex("^(\\d{1,3}\\.){3}\\d{1,3}$")

    fun parseServer(raw: String): ServerConfig {
        val trimmed = raw.trim()
        require(trimmed.isNotEmpty()) { "WireGuard/AmneziaWG configuration is empty" }
        return if (ConfigParser.looksLikeWireguardConf(trimmed)) {
            ConfigParser.parseWireguardConf(trimmed)
        } else {
            ConfigParser.parse(trimmed)
        }
    }

    fun base64ToHex(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (HEX_64.matches(trimmed)) return trimmed.lowercase()

        val standard = trimmed.replace('-', '+').replace('_', '/')
        val bytes = runCatching {
            Base64.Default.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(standard)
        }.getOrNull() ?: return null
        if (bytes.size != 32) return null

        val out = StringBuilder(64)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            out.append(HEX_DIGITS[v ushr 4])
            out.append(HEX_DIGITS[v and 0x0F])
        }
        return out.toString()
    }

    fun isIpLiteral(host: String): Boolean {
        val stripped = stripBracketsAndScope(host)
        if (stripped.isEmpty()) return false
        if (isIpv4Literal(stripped)) return true
        if (':' !in stripped) return false
        return runCatching { java.net.InetAddress.getByName(stripped) != null }.getOrDefault(false)
    }

    fun stripBracketsAndScope(host: String): String {
        val t = host.trim()
        val unbracketed = if (t.startsWith("[") && t.endsWith("]") && t.length > 2) {
            t.substring(1, t.length - 1)
        } else {
            t.removePrefix("[").removeSuffix("]")
        }
        return unbracketed.substringBefore('%').trim()
    }

    private fun isIpv4Literal(value: String): Boolean {
        if (!IPV4_LITERAL.matches(value)) return false
        return value.split('.').all { part ->
            val n = part.toIntOrNull() ?: return false
            n in 0..255
        }
    }

    fun parseCidr(raw: String): Pair<String, Int>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val slash = trimmed.indexOf('/')
        val addrPart = stripBracketsAndScope(if (slash >= 0) trimmed.substring(0, slash) else trimmed)
        if (!isIpLiteral(addrPart)) return null
        val isV6 = ':' in addrPart
        val maxPrefix = if (isV6) 128 else 32
        val prefix = if (slash >= 0) {
            trimmed.substring(slash + 1).trim().toIntOrNull()?.takeIf { it in 0..maxPrefix } ?: return null
        } else {
            maxPrefix
        }
        return addrPart to prefix
    }

    fun normalizeAllowedIp(raw: String): String? =
        parseCidr(raw)?.let { (addr, prefix) -> "$addr/$prefix" }

    fun formatEndpoint(ip: String, port: Int): String {
        require(port in 1..65535) { "Invalid WireGuard endpoint port: $port" }
        val clean = stripBracketsAndScope(ip)
        require(isIpLiteral(clean)) { "WireGuard endpoint must be a resolved IP address: $ip" }
        return if (':' in clean) "[$clean]:$port" else "$clean:$port"
    }

    fun buildUapiConfig(
        server: ServerConfig,
        resolvedHostIp: String,
        enableIpv6: Boolean,
        defaultKeepaliveSeconds: Int = DEFAULT_KEEPALIVE_SEC,
    ): String {
        val privateKeyHex = base64ToHex(server.secretKey)
            ?: throw IllegalArgumentException("Invalid WireGuard private key")
        val publicKeyHex = base64ToHex(server.peerPublicKey)
            ?: throw IllegalArgumentException("Invalid WireGuard peer public key")
        val pskHex = server.preSharedKey?.trim()?.takeIf { it.isNotEmpty() }?.let { psk ->
            base64ToHex(psk) ?: throw IllegalArgumentException("Invalid WireGuard preshared key")
        }

        val allowed = server.allowedIps
            .mapNotNull(::normalizeAllowedIp)
            .filter { enableIpv6 || ':' !in it }
            .ifEmpty {
                if (enableIpv6) listOf("0.0.0.0/0", "::/0") else listOf("0.0.0.0/0")
            }

        val keepalive = (server.wireguardKeepalive ?: defaultKeepaliveSeconds).coerceIn(0, 65535)

        return buildString {
            // Device keys & AmneziaWG obfuscation parameters MUST precede peer keys in UAPI.
            append("private_key=").append(privateKeyHex).append('\n')

            for ((key, rawValue) in server.awg.entries) {
                val normalized = normalizeAwgValue(key, rawValue) ?: continue
                append(key).append('=').append(normalized).append('\n')
            }

            append("replace_peers=true\n")
            append("public_key=").append(publicKeyHex).append('\n')
            if (pskHex != null) {
                append("preshared_key=").append(pskHex).append('\n')
            }
            append("endpoint=").append(formatEndpoint(resolvedHostIp, server.port)).append('\n')
            append("persistent_keepalive_interval=").append(keepalive).append('\n')
            append("replace_allowed_ips=true\n")
            for (cidr in allowed) {
                append("allowed_ip=").append(cidr).append('\n')
            }
        }
    }

    private fun normalizeAwgValue(key: String, rawValue: String): String? {
        val v = rawValue.trim()
        if (v.isEmpty()) return null
        return when (key) {
            "header_protection_key" -> base64ToHex(v) ?: v
            "random_trailers", "disable_cookies" -> when (v.lowercase()) {
                "1", "true", "yes", "on" -> "true"
                "0", "false", "no", "off" -> "false"
                else -> v
            }
            else -> v
        }
    }

    fun isAmneziaObfuscated(server: ServerConfig): Boolean =
        server.protocol == Protocol.AMNEZIAWG || !server.awg.isEmpty

    fun parseIpcStats(ipcOutput: String): WireguardTelemetry {
        var rxTotal = 0L
        var txTotal = 0L
        var handshakeSec = 0L
        var handshakeNsec = 0L
        var latestHandshakeMillis: Long? = null
        var endpoint: String? = null

        fun flushHandshake() {
            if (handshakeSec > 0L) {
                val millis = handshakeSec * 1000L + (handshakeNsec / 1_000_000L)
                val prev = latestHandshakeMillis
                if (prev == null || millis > prev) latestHandshakeMillis = millis
            }
            handshakeSec = 0L
            handshakeNsec = 0L
        }

        ipcOutput.lineSequence().forEach { line ->
            val eq = line.indexOf('=')
            if (eq <= 0) return@forEach
            val key = line.substring(0, eq).trim()
            val value = line.substring(eq + 1).trim()
            when (key) {
                "public_key" -> flushHandshake()
                "rx_bytes" -> rxTotal += value.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                "tx_bytes" -> txTotal += value.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                "last_handshake_time_sec" -> handshakeSec = value.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                "last_handshake_time_nsec" -> handshakeNsec = value.toLongOrNull()?.coerceAtLeast(0L) ?: 0L
                "endpoint" -> if (endpoint == null && value.isNotEmpty()) endpoint = value
            }
        }
        flushHandshake()
        return WireguardTelemetry(
            rxBytes = rxTotal,
            txBytes = txTotal,
            lastHandshakeEpochMillis = latestHandshakeMillis,
            endpoint = endpoint,
        )
    }

    private const val DEFAULT_KEEPALIVE_SEC = 25
    private const val HEX_DIGITS = "0123456789abcdef"
}
