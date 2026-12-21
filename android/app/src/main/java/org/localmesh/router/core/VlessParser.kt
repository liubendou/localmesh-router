package org.localmesh.router.core

import androidx.compose.runtime.Immutable
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale

enum class RoutingMode(
    val key: String,
    val label: String,
    val summary: String,
) {
    FOREIGN_APPS("foreign_apps", "谷歌/TG精选", "仅 Google / YouTube / Telegram(含官方IP) / GitHub / AI / X / Discord 等走代理，国内与内网全直连（推荐默认）"),
    BYPASS_CN("bypass_cn", "绕过大陆", "国内与校园网直连，其余海外域名兜底走代理"),
    GLOBAL("global", "全局", "仅局域网与门户直连，其余流量全部走节点"),
    DIRECT("direct", "直连", "全部流量直连，仅保留 LocalMesh 组网与 PAC"),
    ;

    companion object {
        fun fromKey(raw: String?): RoutingMode = when (raw?.trim()?.lowercase(Locale.US)) {
            "bypass_cn" -> BYPASS_CN
            "global" -> GLOBAL
            "direct" -> DIRECT
            else -> FOREIGN_APPS
        }
    }
}

@Immutable
data class RouterNodeConfig(
    val server: String = "",
    val port: Int = 443,
    val uuid: String = "",
    val sni: String = "",
    val pubkey: String = "",
    val shortId: String = "",
    val xhttpHost: String = "",
    val xhttpPath: String = "/",
    val remark: String = "",
) {
    fun isConfigured(): Boolean =
        server.isNotBlank() && port in 1..65535 && uuid.isNotBlank()

    fun toNodeMap(): Map<String, Any?> = linkedMapOf(
        "server" to server.trim(),
        "port" to port,
        "uuid" to uuid.trim(),
        "sni" to sni.trim(),
        "pubkey" to pubkey.trim(),
        "short_id" to shortId.trim(),
        "xhttp_host" to xhttpHost.trim(),
        "xhttp_path" to normalizePath(xhttpPath),
    )

    companion object {
        fun normalizePath(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return "/"
            return if (trimmed.startsWith("/")) trimmed else "/$trimmed"
        }
    }
}

sealed interface VlessParseResult {
    data class Success(
        val node: RouterNodeConfig,
        val proxyListen: String? = null,
        val pacListen: String? = null,
        val routingMode: RoutingMode? = null,
        val blockAds: Boolean? = null,
        val customRules: String? = null,
        val portalHost: String? = null,
    ) : VlessParseResult

    data class Failure(val reason: String) : VlessParseResult
}

/**
 * Pure Kotlin parser supporting both:
 * 1. `vless://uuid@host:port?security=reality&sni=...&pbk=...&sid=...&type=xhttp&host=...&path=...#备注`
 * 2. JSON object matching either `RouterNodeConfig` or full `RouterConfig` (`{ proxy_listen, pac_listen, node: {...} }`)
 */
object VlessParser {

    fun parse(rawInput: String): VlessParseResult {
        val text = rawInput.trim()
        if (text.isEmpty()) {
            return VlessParseResult.Failure("输入内容为空，请粘贴 vless:// 链接或 JSON 配置")
        }
        return when {
            text.startsWith("vless://", ignoreCase = true) -> parseVlessUri(text)
            text.startsWith("{") -> parseJsonConfig(text)
            else -> VlessParseResult.Failure("不支持的格式：请以 vless:// 开头或粘贴有效 JSON 对象")
        }
    }

    fun parseVlessUri(uri: String): VlessParseResult {
        val body = uri.trim().removePrefixIgnoreCase("vless://")
        if (body.isEmpty()) {
            return VlessParseResult.Failure("vless:// 链接缺少内容")
        }

        val hashIdx = body.indexOf('#')
        val withoutFragment = if (hashIdx >= 0) body.substring(0, hashIdx) else body
        val remark = if (hashIdx >= 0) safeDecode(body.substring(hashIdx + 1)) else ""

        val queryIdx = withoutFragment.indexOf('?')
        val authority = if (queryIdx >= 0) withoutFragment.substring(0, queryIdx) else withoutFragment
        val queryString = if (queryIdx >= 0) withoutFragment.substring(queryIdx + 1) else ""

        val atIdx = authority.lastIndexOf('@')
        if (atIdx <= 0 || atIdx >= authority.length - 1) {
            return VlessParseResult.Failure("vless:// 缺少 uuid@host:port 结构")
        }

        val uuid = safeDecode(authority.substring(0, atIdx)).trim()
        val hostPort = authority.substring(atIdx + 1).trim()
        if (uuid.isEmpty()) {
            return VlessParseResult.Failure("vless:// 中 UUID 为空")
        }

        val (server, port) = parseHostPort(hostPort)
            ?: return VlessParseResult.Failure("无法解析服务器地址或端口：$hostPort")

        if (server.isBlank()) {
            return VlessParseResult.Failure("服务器地址不能为空")
        }
        if (port !in 1..65535) {
            return VlessParseResult.Failure("端口超出有效范围 (1-65535)：$port")
        }

        val params = parseQueryParams(queryString)
        val sni = firstNonBlank(params, "sni", "servername", "peer")
        val pubkey = firstNonBlank(params, "pbk", "pubkey", "publickey", "public_key")
        val shortId = firstNonBlank(params, "sid", "shortid", "short_id")
        val xhttpHost = firstNonBlank(params, "host", "xhttp_host", "xhttphost").ifBlank { sni }
        val xhttpPath = RouterNodeConfig.normalizePath(
            firstNonBlank(params, "path", "xhttp_path", "xhttppath").ifBlank { "/" }
        )

        return VlessParseResult.Success(
            node = RouterNodeConfig(
                server = server,
                port = port,
                uuid = uuid,
                sni = sni,
                pubkey = pubkey,
                shortId = shortId,
                xhttpHost = xhttpHost,
                xhttpPath = xhttpPath,
                remark = remark.trim(),
            )
        )
    }

    fun parseJsonConfig(json: String): VlessParseResult {
        val root = try {
            MiniJson.parseObject(json)
        } catch (e: IllegalArgumentException) {
            return VlessParseResult.Failure("JSON 解析失败：${e.message ?: "格式错误"}")
        }

        val proxyListen = root.optString("proxy_listen").ifBlank { null }
        val pacListen = root.optString("pac_listen").ifBlank { null }
        val routingMode = if (root.containsKey("routing_mode")) {
            RoutingMode.fromKey(root.optString("routing_mode"))
        } else {
            null
        }
        val blockAds = if (root.containsKey("block_ads")) root.optBoolean("block_ads", false) else null
        val customRules = if (root.containsKey("custom_rules")) root.optString("custom_rules") else null
        val portalHost = root.optString("portal_host").trim().ifBlank { null }
        val nodeObj = root.optObject("node") ?: root

        val server = firstNonBlankJson(nodeObj, "server", "host_addr", "address")
        val portRaw = nodeObj["port"]
        val port = when (portRaw) {
            null -> 443
            is Number -> portRaw.toInt()
            is String -> portRaw.trim().toIntOrNull()
                ?: return VlessParseResult.Failure("JSON 端口不是有效整数：$portRaw")
            else -> return VlessParseResult.Failure("JSON 端口字段类型无效")
        }
        val uuid = firstNonBlankJson(nodeObj, "uuid", "id")
        val sni = firstNonBlankJson(nodeObj, "sni", "server_name", "serverName")
        val pubkey = firstNonBlankJson(nodeObj, "pubkey", "public_key", "publicKey", "pbk")
        val shortId = firstNonBlankJson(nodeObj, "short_id", "shortId", "sid")
        val xhttpHost = firstNonBlankJson(nodeObj, "xhttp_host", "xhttpHost", "host").ifBlank { sni }
        val xhttpPath = RouterNodeConfig.normalizePath(
            firstNonBlankJson(nodeObj, "xhttp_path", "xhttpPath", "path").ifBlank { "/" }
        )
        val remark = firstNonBlankJson(nodeObj, "remark", "name", "tag")

        if (server.isBlank()) {
            return VlessParseResult.Failure("JSON 缺少 server 字段")
        }
        if (port !in 1..65535) {
            return VlessParseResult.Failure("JSON 端口超出范围 (1-65535)：$port")
        }
        if (uuid.isBlank()) {
            return VlessParseResult.Failure("JSON 缺少 uuid 字段")
        }

        return VlessParseResult.Success(
            node = RouterNodeConfig(
                server = server,
                port = port,
                uuid = uuid,
                sni = sni,
                pubkey = pubkey,
                shortId = shortId,
                xhttpHost = xhttpHost,
                xhttpPath = xhttpPath,
                remark = remark,
            ),
            proxyListen = proxyListen,
            pacListen = pacListen,
            routingMode = routingMode,
            blockAds = blockAds,
            customRules = customRules,
            portalHost = portalHost,
        )
    }

    fun toRouterConfigJson(
        proxyListen: String,
        pacListen: String,
        node: RouterNodeConfig?,
        routingMode: RoutingMode = RoutingMode.FOREIGN_APPS,
        blockAds: Boolean = false,
        customRules: String = "",
        portalHost: String? = null,
        appApkPath: String? = null,
    ): String {
        val nodeValue: Any? = if (node != null && node.isConfigured()) node.toNodeMap() else null
        val cleanPortalHost = portalHost?.trim()?.trimEnd('.')?.lowercase(Locale.US)?.ifBlank { null }
        val cleanApkPath = appApkPath?.trim()?.takeIf { it.isNotEmpty() && it.endsWith(".apk", ignoreCase = true) }
        val map = linkedMapOf<String, Any?>(
            "proxy_listen" to proxyListen.trim(),
            "pac_listen" to pacListen.trim(),
            "node" to nodeValue,
            "routing_mode" to routingMode.key,
            "block_ads" to blockAds,
            "custom_rules" to customRules.trim(),
            "portal_host" to cleanPortalHost,
        )
        if (cleanApkPath != null) {
            map["app_apk_path"] = cleanApkPath
        }
        return MiniJson.stringify(map)
    }

    fun extractHostFromUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        val withScheme = if (trimmed.contains("://")) trimmed else "http://$trimmed"
        val host = try {
            URI(withScheme).host
        } catch (_: Exception) {
            null
        } ?: return null
        val normalized = host.trim()
            .removePrefix("[")
            .removeSuffix("]")
            .trimEnd('.')
            .lowercase(Locale.US)
        return normalized.ifBlank { null }
    }

    fun toVlessUri(node: RouterNodeConfig): String {
        val encodedHost = if (node.server.contains(':') && !node.server.startsWith('[')) {
            "[${node.server.trim()}]"
        } else {
            node.server.trim()
        }
        val params = buildList {
            add("encryption=none")
            add("security=reality")
            add("type=xhttp")
            if (node.sni.isNotBlank()) add("sni=${encode(node.sni.trim())}")
            if (node.pubkey.isNotBlank()) add("pbk=${encode(node.pubkey.trim())}")
            if (node.shortId.isNotBlank()) add("sid=${encode(node.shortId.trim())}")
            if (node.xhttpHost.isNotBlank()) add("host=${encode(node.xhttpHost.trim())}")
            add("path=${encode(RouterNodeConfig.normalizePath(node.xhttpPath))}")
        }.joinToString("&")
        val fragment = if (node.remark.isNotBlank()) "#${encode(node.remark.trim())}" else ""
        return "vless://${encode(node.uuid.trim())}@$encodedHost:${node.port}?$params$fragment"
    }

    private fun parseHostPort(hostPort: String): Pair<String, Int>? {
        val trimmed = hostPort.trim()
        return if (trimmed.startsWith("[")) {
            val closeBracket = trimmed.indexOf(']')
            if (closeBracket <= 1) return null
            val host = trimmed.substring(1, closeBracket)
            val rest = trimmed.substring(closeBracket + 1)
            val port = when {
                rest.isEmpty() -> 443
                rest.startsWith(":") -> rest.substring(1).toIntOrNull() ?: return null
                else -> return null
            }
            host to port
        } else {
            val colonIdx = trimmed.lastIndexOf(':')
            if (colonIdx < 0) {
                trimmed to 443
            } else {
                val host = trimmed.substring(0, colonIdx)
                val port = trimmed.substring(colonIdx + 1).toIntOrNull() ?: return null
                host to port
            }
        }
    }

    private fun parseQueryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val result = LinkedHashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isBlank()) continue
            val eqIdx = pair.indexOf('=')
            val key = if (eqIdx >= 0) pair.substring(0, eqIdx) else pair
            val value = if (eqIdx >= 0) pair.substring(eqIdx + 1) else ""
            val decodedKey = safeDecode(key).trim().lowercase()
            if (decodedKey.isNotEmpty()) {
                result[decodedKey] = safeDecode(value)
            }
        }
        return result
    }

    private fun firstNonBlank(map: Map<String, String>, vararg keys: String): String {
        for (k in keys) {
            val v = map[k.lowercase()]
            if (!v.isNullOrBlank()) return v.trim()
        }
        return ""
    }

    private fun firstNonBlankJson(map: Map<String, Any?>, vararg keys: String): String {
        for (k in keys) {
            val v = map.optString(k)
            if (v.isNotBlank()) return v.trim()
        }
        return ""
    }

    private fun safeDecode(raw: String): String = try {
        URLDecoder.decode(raw, StandardCharsets.UTF_8.name())
    } catch (_: IllegalArgumentException) {
        raw
    }

    private fun encode(raw: String): String =
        URLEncoder.encode(raw, StandardCharsets.UTF_8.name()).replace("+", "%20")

    private fun String.removePrefixIgnoreCase(prefix: String): String =
        if (this.startsWith(prefix, ignoreCase = true)) this.substring(prefix.length) else this
}
