package org.localmesh.router.core

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.localmesh.router.bridge.BridgeResult
import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

@Immutable
data class SubscriptionParseResult(
    val nodes: ImmutableList<RouterNodeConfig> = persistentListOf(),
    val summaryLines: ImmutableList<String> = persistentListOf(),
    val totalLines: Int = 0,
    val skippedUnsupported: Int = 0,
)

/**
 * Pure-Kotlin HTTPS subscription fetcher & parser.
 * - Strictly enforces `https://` (including redirect hops) so no cleartext traffic is ever allowed.
 * - Uses a built-in RFC 4648 Base64 decoder so it works on Android minSdk 24+ and JVM unit tests.
 */
object SubscriptionFetcher {

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_BODY_BYTES = 2 * 1024 * 1024
    private const val MAX_REDIRECTS = 3

    private val INFO_KEYWORDS = listOf(
        "剩余流量", "套餐到期", "到期时间", "距离下次重置", "流量重置",
        "最新地址", "订阅地址", "expire", "traffic",
    )

    fun fetch(rawUrl: String): BridgeResult<SubscriptionParseResult> {
        val initialUrl = rawUrl.trim()
        if (!isStrictHttpsUrl(initialUrl)) {
            return BridgeResult.Err("仅支持 https:// 开头的订阅链接（禁止明文 HTTP）")
        }

        var currentUrl = initialUrl
        var redirects = 0
        while (true) {
            var conn: HttpsURLConnection? = null
            try {
                val url = URL(currentUrl)
                val opened = url.openConnection()
                conn = opened as? HttpsURLConnection
                    ?: return BridgeResult.Err("订阅链接必须使用 HTTPS 连接")
                conn.requestMethod = "GET"
                conn.instanceFollowRedirects = false
                conn.connectTimeout = CONNECT_TIMEOUT_MS
                conn.readTimeout = READ_TIMEOUT_MS
                conn.setRequestProperty("Accept", "text/plain, */*")
                conn.setRequestProperty("User-Agent", "LocalMeshRouter/1.0")

                val code = conn.responseCode
                if (code in listOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location")?.trim().orEmpty()
                    if (location.isEmpty() || redirects >= MAX_REDIRECTS) {
                        return BridgeResult.Err("订阅重定向异常或次数过多（HTTP $code）")
                    }
                    val resolved = URI(currentUrl).resolve(location).toString()
                    if (!isStrictHttpsUrl(resolved)) {
                        return BridgeResult.Err("已拒绝不安全的非 HTTPS 重定向目标")
                    }
                    currentUrl = resolved
                    redirects++
                    continue
                }

                if (code !in 200..299) {
                    return BridgeResult.Err("拉取订阅失败（HTTP $code）")
                }

                val body = conn.inputStream.use { readBoundedUtf8(it, MAX_BODY_BYTES) }
                    ?: return BridgeResult.Err("订阅内容过大（超过 2 MB 上限）")

                val headerSummary = parseUserInfoHeader(conn.getHeaderField("subscription-userinfo"))
                val parsed = parseSubscriptionBody(body, headerSummary)
                return if (parsed.nodes.isEmpty() && parsed.summaryLines.isEmpty()) {
                    BridgeResult.Err("订阅中未解析到支持的 VLESS REALITY + XHTTP 节点")
                } else {
                    BridgeResult.Ok(parsed)
                }
            } catch (e: Exception) {
                return BridgeResult.Err("订阅请求失败：${e.message ?: e.javaClass.simpleName}")
            } finally {
                conn?.disconnect()
            }
        }
    }

    fun isStrictHttpsUrl(rawUrl: String): Boolean {
        val text = rawUrl.trim()
        if (text.isEmpty()) return false
        return try {
            val uri = URI(text)
            uri.scheme.equals("https", ignoreCase = true) && !uri.host.isNullOrBlank()
        } catch (_: Exception) {
            false
        }
    }

    fun parseSubscriptionBody(
        rawBody: String,
        extraSummary: List<String> = emptyList(),
    ): SubscriptionParseResult {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) {
            return SubscriptionParseResult(summaryLines = extraSummary.toImmutableList())
        }

        val decodedText = if (looksLikePlainUriList(trimmed)) {
            trimmed
        } else {
            decodeBase64Flexible(trimmed) ?: trimmed
        }

        val nodes = ArrayList<RouterNodeConfig>()
        val summary = ArrayList<String>(extraSummary)
        var totalLines = 0
        var skipped = 0

        for (rawLine in decodedText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith('#')) continue
            totalLines++

            if (!line.startsWith("vless://", ignoreCase = true)) {
                skipped++
                continue
            }

            if (!isRealityXhttpVless(line)) {
                skipped++
                continue
            }

            val parsed = VlessParser.parseVlessUri(line)
            if (parsed is VlessParseResult.Success) {
                val node = parsed.node
                if (isInfoPseudoNode(node.remark)) {
                    val clean = node.remark.trim()
                    if (clean.isNotEmpty() && !summary.contains(clean)) {
                        summary.add(clean)
                    }
                } else {
                    nodes.add(node)
                }
            } else {
                skipped++
            }
        }

        return SubscriptionParseResult(
            nodes = nodes.toImmutableList(),
            summaryLines = summary.toImmutableList(),
            totalLines = totalLines,
            skippedUnsupported = skipped,
        )
    }

    fun isRealityXhttpVless(uri: String): Boolean {
        val withoutFragment = uri.substringBefore('#')
        val query = withoutFragment.substringAfter('?', missingDelimiterValue = "")
        if (query.isEmpty()) return false
        var security = ""
        var type = ""
        for (pair in query.split('&')) {
            val eq = pair.indexOf('=')
            if (eq <= 0) continue
            val key = pair.substring(0, eq).trim().lowercase(Locale.US)
            val value = try {
                URLDecoder.decode(pair.substring(eq + 1), StandardCharsets.UTF_8.name())
            } catch (_: IllegalArgumentException) {
                pair.substring(eq + 1)
            }.trim().lowercase(Locale.US)
            when (key) {
                "security" -> security = value
                "type" -> type = value
            }
        }
        return security == "reality" && type == "xhttp"
    }

    fun encodeNodesJson(nodes: List<RouterNodeConfig>): String {
        val arr = nodes.map { node ->
            linkedMapOf(
                "server" to node.server,
                "port" to node.port,
                "uuid" to node.uuid,
                "sni" to node.sni,
                "pubkey" to node.pubkey,
                "short_id" to node.shortId,
                "xhttp_host" to node.xhttpHost,
                "xhttp_path" to RouterNodeConfig.normalizePath(node.xhttpPath),
                "remark" to node.remark,
            )
        }
        return MiniJson.stringify(arr)
    }

    @Suppress("UNCHECKED_CAST")
    fun decodeNodesJson(json: String): ImmutableList<RouterNodeConfig> {
        val trimmed = json.trim()
        if (trimmed.isEmpty()) return persistentListOf()
        val parsed = try {
            MiniJson.parse(trimmed)
        } catch (_: IllegalArgumentException) {
            return persistentListOf()
        }
        val list = parsed as? List<*> ?: return persistentListOf()
        return list.mapNotNull { item ->
            val m = item as? Map<String, Any?> ?: return@mapNotNull null
            val node = RouterNodeConfig(
                server = m.optString("server"),
                port = m.optInt("port", 443).coerceIn(1, 65535),
                uuid = m.optString("uuid"),
                sni = m.optString("sni"),
                pubkey = m.optString("pubkey"),
                shortId = m.optString("short_id"),
                xhttpHost = m.optString("xhttp_host"),
                xhttpPath = RouterNodeConfig.normalizePath(m.optString("xhttp_path", "/")),
                remark = m.optString("remark"),
            )
            node.takeIf { it.isConfigured() }
        }.toImmutableList()
    }

    internal fun decodeBase64Flexible(raw: String): String? {
        val cleaned = buildString(raw.length) {
            for (ch in raw) {
                when (ch) {
                    ' ', '\n', '\r', '\t' -> Unit
                    '-' -> append('+')
                    '_' -> append('/')
                    else -> append(ch)
                }
            }
        }
        if (cleaned.isEmpty()) return null
        val padded = when (cleaned.length % 4) {
            2 -> "$cleaned=="
            3 -> "$cleaned="
            1 -> return null
            else -> cleaned
        }
        val bytes = decodeBase64Bytes(padded) ?: return null
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun decodeBase64Bytes(input: String): ByteArray? {
        val out = ByteArrayOutputStream((input.length * 3) / 4)
        var i = 0
        while (i < input.length) {
            val c0 = base64Index(input[i++])
            val c1 = base64Index(input[i++])
            val ch2 = input[i++]
            val ch3 = input[i++]
            val c2 = if (ch2 == '=') -2 else base64Index(ch2)
            val c3 = if (ch3 == '=') -2 else base64Index(ch3)
            if (c0 < 0 || c1 < 0 || c2 == -1 || c3 == -1) return null

            val b0 = (c0 shl 2) or (c1 shr 4)
            out.write(b0 and 0xFF)
            if (c2 >= 0) {
                val b1 = ((c1 and 0x0F) shl 4) or (c2 shr 2)
                out.write(b1 and 0xFF)
                if (c3 >= 0) {
                    val b2 = ((c2 and 0x03) shl 6) or c3
                    out.write(b2 and 0xFF)
                }
            }
        }
        return out.toByteArray()
    }

    private fun base64Index(ch: Char): Int = when (ch) {
        in 'A'..'Z' -> ch.code - 'A'.code
        in 'a'..'z' -> ch.code - 'a'.code + 26
        in '0'..'9' -> ch.code - '0'.code + 52
        '+' -> 62
        '/' -> 63
        else -> -1
    }

    private fun looksLikePlainUriList(text: String): Boolean =
        text.contains("://") && (
            text.startsWith("vless://", ignoreCase = true) ||
                text.startsWith("hysteria2://", ignoreCase = true) ||
                text.startsWith("vmess://", ignoreCase = true) ||
                text.startsWith("trojan://", ignoreCase = true) ||
                text.startsWith("ss://", ignoreCase = true) ||
                text.contains("\nvless://", ignoreCase = true)
            )

    private fun isInfoPseudoNode(remark: String): Boolean {
        val lower = remark.lowercase(Locale.US)
        return INFO_KEYWORDS.any { lower.contains(it.lowercase(Locale.US)) }
    }

    private fun parseUserInfoHeader(header: String?): List<String> {
        if (header.isNullOrBlank()) return emptyList()
        val kv = LinkedHashMap<String, Long>()
        for (part in header.split(';')) {
            val eq = part.indexOf('=')
            if (eq > 0) {
                val key = part.substring(0, eq).trim().lowercase(Locale.US)
                val value = part.substring(eq + 1).trim().toLongOrNull()
                if (value != null) kv[key] = value
            }
        }
        val lines = ArrayList<String>(2)
        val used = (kv["upload"] ?: 0L) + (kv["download"] ?: 0L)
        val total = kv["total"] ?: 0L
        if (total > 0L) {
            val remain = (total - used).coerceAtLeast(0L)
            lines.add("剩余流量：${Formatters.formatBytes(remain)} / ${Formatters.formatBytes(total)}")
        }
        val expire = kv["expire"] ?: 0L
        if (expire > 0L) {
            val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            lines.add("套餐到期：${sdf.format(Date(expire * 1000L))}")
        }
        return lines
    }

    private fun readBoundedUtf8(stream: java.io.InputStream, maxBytes: Int): String? {
        val buffer = ByteArray(8192)
        val out = ByteArrayOutputStream()
        var total = 0
        while (true) {
            val read = stream.read(buffer)
            if (read <= 0) break
            total += read
            if (total > maxBytes) return null
            out.write(buffer, 0, read)
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }
}
