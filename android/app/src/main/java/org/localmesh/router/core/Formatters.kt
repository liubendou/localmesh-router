package org.localmesh.router.core

import java.util.Locale

object Formatters {

    fun formatBytes(bytes: Long): String {
        val safe = bytes.coerceAtLeast(0L)
        return when {
            safe < 1024L -> "$safe B"
            safe < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safe / 1024.0)
            safe < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f MB", safe / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", safe / (1024.0 * 1024.0 * 1024.0))
        }
    }

    /**
     * Parses a QR code or pasted pairing string into `(addr, code)`.
     * Supports:
     * - `localmesh://pair?addr=192.168.43.1:7777&code=123456`
     * - `{"addr":"192.168.43.1:7777","code":"123456"}`
     * - `192.168.43.1:7777|123456`
     */
    fun parsePairingPayload(raw: String): Pair<String, String>? {
        val text = raw.trim()
        if (text.isEmpty()) return null

        if (text.startsWith("localmesh://", ignoreCase = true)) {
            val queryIdx = text.indexOf('?')
            if (queryIdx < 0) return null
            val params = LinkedHashMap<String, String>()
            for (pair in text.substring(queryIdx + 1).split('&')) {
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    params[pair.substring(0, eq).lowercase()] = pair.substring(eq + 1)
                }
            }
            val addr = params["addr"].orEmpty().trim()
            val code = params["code"].orEmpty().ifBlank { params["pairing_code"].orEmpty() }.trim()
            return if (addr.isNotEmpty() && code.isNotEmpty()) addr to code else null
        }

        if (text.startsWith("{")) {
            val obj = try {
                MiniJson.parseObject(text)
            } catch (_: IllegalArgumentException) {
                return null
            }
            val addr = obj.optString("addr").ifBlank {
                val ip = obj.optString("ip")
                val port = obj.optInt("quic_port", obj.optInt("port", 7777))
                if (ip.isNotBlank()) "$ip:$port" else ""
            }.trim()
            val code = obj.optString("code")
                .ifBlank { obj.optString("pairing_code") }
                .trim()
            return if (addr.isNotEmpty() && code.isNotEmpty()) addr to code else null
        }

        val sep = text.indexOf('|')
        if (sep > 0) {
            val addr = text.substring(0, sep).trim()
            val code = text.substring(sep + 1).trim()
            return if (addr.isNotEmpty() && code.isNotEmpty()) addr to code else null
        }

        return null
    }

    fun buildPairingQrPayload(ip: String, quicPort: Int, code: String): String =
        "localmesh://pair?addr=$ip:$quicPort&code=$code"

    /**
     * Builds a standard ZXing/Android Wi-Fi QR payload (`WIFI:T:WPA;S:...;P:...;;`).
     * Escapes `\`, `;`, `,`, and `:` characters per spec.
     */
    fun buildWifiQrPayload(ssid: String, password: String): String {
        val escapedSsid = escapeWifiField(ssid.trim())
        val trimmedPass = password
        return if (trimmedPass.isEmpty()) {
            "WIFI:T:nopass;S:$escapedSsid;;"
        } else {
            "WIFI:T:WPA;S:$escapedSsid;P:${escapeWifiField(trimmedPass)};;"
        }
    }

    private fun escapeWifiField(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when (ch) {
                '\\', ';', ',', ':' -> {
                    append('\\')
                    append(ch)
                }
                else -> append(ch)
            }
        }
    }

    fun buildEsp32ConfigSnippet(
        hotspotIp: String,
        proxyPort: Int,
        pacPort: Int,
        upstreamIp: String?,
    ): String = buildString {
        appendLine("// ESP32-S3 2.4GHz 穿墙延伸中继接入参考")
        appendLine("// 1. 连接本机手机热点（推荐开启 2.4GHz 兼容频段给 ESP32）")
        appendLine("UPSTREAM_SSID=\"<你的手机热点名称>\"")
        appendLine("UPSTREAM_PASS=\"<你的手机热点密码>\"")
        appendLine()
        appendLine("// 2. 本机软路由代理与 PAC 地址（推荐使用 socks5h:// 防止本地 DNS 泄露）")
        appendLine("PROXY_HOST=\"$hotspotIp\"")
        appendLine("PROXY_PORT=$proxyPort")
        appendLine("PROXY_URL=\"socks5h://$hotspotIp:$proxyPort\"")
        appendLine("HTTP_PROXY_URL=\"http://$hotspotIp:$proxyPort\"")
        appendLine("PAC_URL=\"http://$hotspotIp:$pacPort/proxy.pac\"")
        if (!upstreamIp.isNullOrBlank() && upstreamIp != hotspotIp) {
            appendLine("// 参考上游 Wi-Fi 地址：$upstreamIp")
        }
    }
}
