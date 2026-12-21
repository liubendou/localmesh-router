package org.localmesh.router.bridge

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import org.localmesh.router.core.Formatters
import org.localmesh.router.core.MiniJson
import org.localmesh.router.core.optBoolean
import org.localmesh.router.core.optInt
import org.localmesh.router.core.optList
import org.localmesh.router.core.optLong
import org.localmesh.router.core.optObject
import org.localmesh.router.core.optString
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface BridgeResult<out T> {
    data class Ok<T>(val value: T) : BridgeResult<T>
    data class Err(val message: String) : BridgeResult<Nothing>
}

@Immutable
data class MeshInfo(
    val running: Boolean = false,
    val deviceId: String = "",
    val shortId: String = "",
    val deviceName: String = "",
    val platform: String = "android",
    val quicPort: Int = 7777,
    val webPort: Int = 7788,
    val pairingCode: String = "",
    val pairingTtlSecs: Int = 0,
    val lanIps: ImmutableList<String> = persistentListOf(),
)

@Immutable
data class MeshPeer(
    val deviceId: String,
    val name: String,
    val addr: String,
    val platform: String = "",
    val trusted: Boolean = false,
    val online: Boolean = true,
)

@Immutable
data class MeshPeersSnapshot(
    val discovered: ImmutableList<MeshPeer> = persistentListOf(),
    val trusted: ImmutableList<MeshPeer> = persistentListOf(),
)

@Immutable
data class MeshEventItem(
    val title: String,
    val detail: String = "",
    val timestamp: String = "",
    val kind: String = "info",
)

@Immutable
data class ConnectedClient(
    val ip: String,
    val source: String = "proxy",
    val label: String = "",
)

@Immutable
data class RouterStatus(
    val proxyRunning: Boolean = false,
    val pacRunning: Boolean = false,
    val proxyListen: String = "0.0.0.0:1080",
    val pacListen: String = "0.0.0.0:8088",
    val nodeConfigured: Boolean = false,
    val nodeServer: String = "",
    val activeConnections: Int = 0,
    val totalConnections: Long = 0L,
    val bytesUp: Long = 0L,
    val bytesDown: Long = 0L,
    val lastError: String = "",
    val recentLogs: ImmutableList<String> = persistentListOf(),
    val connectedClients: ImmutableList<ConnectedClient> = persistentListOf(),
    val verseOnlineCount: Int = 0,
)

@Immutable
data class NodeTestResult(
    val statusCode: Int = 0,
    val latencyMs: Long = 0L,
    val detail: String = "",
)

@Immutable
data class PortalProbeResult(
    val online: Boolean = false,
    val captivePortal: Boolean = false,
    val statusCode: Int = 0,
    val redirectUrl: String = "",
    val latencyMs: Long = 0L,
)

interface EngineClient {
    val isNativeAvailable: Boolean
    val nativeLoadError: String?

    fun startMesh(
        deviceName: String,
        dataDir: String,
        receiveDir: String,
        shareDir: String,
        quicPort: Int,
        discoveryPort: Int,
        webPort: Int,
    ): BridgeResult<Unit>

    fun stopMesh(): BridgeResult<Unit>
    fun getMeshInfo(): BridgeResult<MeshInfo>
    fun rotatePairingCode(): BridgeResult<String>
    fun getMeshPeers(): BridgeResult<MeshPeersSnapshot>
    fun getMeshEvents(): BridgeResult<ImmutableList<MeshEventItem>>
    fun pairWith(addr: String, code: String): BridgeResult<Unit>
    fun sendPath(addr: String, path: String): BridgeResult<String>
    fun broadcastPath(addrsCsv: String, path: String): BridgeResult<String>

    fun startRouter(configJson: String): BridgeResult<Unit>
    fun stopRouter(): BridgeResult<Unit>
    fun getRouterStatus(): BridgeResult<RouterStatus>
    fun testRouterNode(configJson: String): BridgeResult<NodeTestResult>
    fun probePortal(probeUrl: String): BridgeResult<PortalProbeResult>
}

/**
 * Locked JNI bridge aligned 100% with `libmesh_router.so`.
 *
 * Class name and all 14 `@JvmStatic external fun` signatures MUST NOT be renamed
 * or stripped by R8 (protected via `proguard-rules.pro`).
 */
object MeshRouterBridge {

    val loadError: String?
    val isNativeLoaded: Boolean

    init {
        val result = runCatching {
            System.loadLibrary("mesh_router")
        }
        isNativeLoaded = result.isSuccess
        loadError = result.exceptionOrNull()?.let { err ->
            "未能加载 libmesh_router.so（${err.javaClass.simpleName}: ${err.message ?: "未找到原生库"}）"
        }
    }

    @JvmStatic
    external fun nativeStartMesh(
        deviceName: String,
        dataDir: String,
        receiveDir: String,
        shareDir: String,
        quicPort: Int,
        discoveryPort: Int,
        webPort: Int,
    ): String

    @JvmStatic
    external fun nativeStopMesh(): String

    @JvmStatic
    external fun nativeGetMeshInfo(): String

    @JvmStatic
    external fun nativeRotatePairingCode(): String

    @JvmStatic
    external fun nativeGetMeshPeers(): String

    @JvmStatic
    external fun nativeGetMeshEvents(): String

    @JvmStatic
    external fun nativePairWith(addr: String, code: String): String

    @JvmStatic
    external fun nativeSendPath(addr: String, path: String): String

    @JvmStatic
    external fun nativeBroadcastPath(addrsCsv: String, path: String): String

    @JvmStatic
    external fun nativeStartRouter(configJson: String): String

    @JvmStatic
    external fun nativeStopRouter(): String

    @JvmStatic
    external fun nativeGetRouterStatus(): String

    @JvmStatic
    external fun nativeTestRouterNode(configJson: String): String

    @JvmStatic
    external fun nativeProbePortal(probeUrl: String): String

    fun <T> callJson(
        invoke: () -> String,
        decode: (Map<String, Any?>) -> T,
    ): BridgeResult<T> = callJsonRaw(invoke) { data ->
        @Suppress("UNCHECKED_CAST")
        decode(data as? Map<String, Any?> ?: emptyMap())
    }

    fun <T> callJsonRaw(
        invoke: () -> String,
        decode: (Any?) -> T,
    ): BridgeResult<T> {
        if (!isNativeLoaded) {
            return BridgeResult.Err(loadError ?: "原生引擎 libmesh_router.so 未加载")
        }
        val raw = try {
            invoke()
        } catch (e: UnsatisfiedLinkError) {
            return BridgeResult.Err("JNI 符号调用失败：${e.message ?: "未知链接错误"}")
        } catch (e: Throwable) {
            return BridgeResult.Err("原生引擎调用异常：${e.message ?: e.javaClass.simpleName}")
        }

        val root = try {
            MiniJson.parseObject(raw)
        } catch (e: IllegalArgumentException) {
            return BridgeResult.Err("原生引擎返回无效 JSON：${e.message}")
        }

        val ok = root.optBoolean("ok", false)
        if (!ok) {
            return BridgeResult.Err(root.optString("error").ifBlank { "原生引擎操作失败" })
        }
        return try {
            BridgeResult.Ok(decode(root["data"]))
        } catch (e: Exception) {
            BridgeResult.Err("解析原生引擎数据失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    fun parseMeshInfo(data: Map<String, Any?>): MeshInfo = MeshInfo(
        running = data.optBoolean("running"),
        deviceId = data.optString("device_id"),
        shortId = data.optString("short_id"),
        deviceName = data.optString("device_name"),
        platform = data.optString("platform", "android"),
        quicPort = data.optInt("quic_port", 7777),
        webPort = data.optInt("web_port", 7788),
        pairingCode = data.optString("pairing_code"),
        pairingTtlSecs = data.optInt("pairing_ttl_secs", 0),
        lanIps = data.optList("lan_ips").mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }.toImmutableList(),
    )

    fun parseMeshPeers(data: Map<String, Any?>): MeshPeersSnapshot {
        val discovered = data.optList("discovered").mapNotNull { parsePeerItem(it, trustedDefault = false) }
        val trusted = data.optList("trusted").mapNotNull { parsePeerItem(it, trustedDefault = true) }
        return MeshPeersSnapshot(
            discovered = discovered.toImmutableList(),
            trusted = trusted.toImmutableList(),
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun parsePeerItem(raw: Any?, trustedDefault: Boolean): MeshPeer? {
        val map = raw as? Map<String, Any?> ?: return null
        val quicPort = map.optInt("quic_port", map.optInt("port", 7777))
        val firstAddress = map.optList("addresses")
            .mapNotNull { it?.toString()?.trim()?.takeIf(String::isNotBlank) }
            .firstOrNull()
        val addr = map.optString("addr").trim()
            .ifBlank { map.optString("last_addr").trim() }
            .ifBlank {
                val ip = map.optString("source_ip").trim()
                    .ifBlank { firstAddress.orEmpty() }
                    .ifBlank { map.optString("ip").trim() }
                formatHostPort(ip, quicPort)
            }
        val deviceId = map.optString("device_id")
            .ifBlank { map.optString("id") }
            .ifBlank { addr }
        if (deviceId.isBlank() && addr.isBlank()) return null
        val name = map.optString("device_name")
            .ifBlank { map.optString("name") }
            .ifBlank { deviceId.take(8) }
        return MeshPeer(
            deviceId = deviceId,
            name = name,
            addr = addr,
            platform = map.optString("platform"),
            trusted = map.optBoolean("trusted", trustedDefault),
            online = map.optBoolean("online", true),
        )
    }

    private fun formatHostPort(rawHost: String, port: Int): String {
        val host = rawHost.trim()
        if (host.isEmpty()) return ""
        // Already includes port (e.g. "192.168.43.1:7777" or "[fe80::1]:7777")
        if (host.startsWith("[") && host.contains("]:")) return host
        if (host.count { it == ':' } == 1) return host
        return if (host.contains(':')) {
            val clean = host.removePrefix("[").removeSuffix("]")
            "[$clean]:$port"
        } else {
            "$host:$port"
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun parseMeshEvents(data: Map<String, Any?>): ImmutableList<MeshEventItem> {
        return data.optList("events").mapNotNull { item ->
            when (item) {
                is String -> MeshEventItem(title = item)
                is Map<*, *> -> {
                    val m = item as Map<String, Any?>
                    val direction = m.optString("direction").trim()
                    val relativePath = m.optString("relative_path").trim()
                    if (direction.isNotEmpty() || relativePath.isNotEmpty()) {
                        val dirLabel = when (direction.lowercase(Locale.US)) {
                            "send", "outbound", "upload", "tx" -> "发送"
                            "receive", "recv", "inbound", "download", "rx" -> "接收"
                            "" -> "传输"
                            else -> direction
                        }
                        val totalSize = m.optLong("total_size", 0L)
                        val transferred = m.optLong("bytes_transferred", 0L)
                        val skipped = m.optBoolean("skipped_existing", false)
                        val resumed = m.optBoolean("resumed", false)
                        val batched = m.optBoolean("batched", false)
                        val relayed = m.optInt("p2p_relayed_chunks", 0)
                        val peerId = m.optString("peer_id").trim()
                        val tsMs = m.optLong("timestamp_ms", 0L)

                        val parts = ArrayList<String>(4)
                        if (skipped) {
                            parts.add("已存在跳过")
                        } else if (totalSize > 0L || transferred > 0L) {
                            parts.add("${Formatters.formatBytes(transferred)} / ${Formatters.formatBytes(totalSize)}")
                        }
                        if (resumed) parts.add("断点续传")
                        if (batched) parts.add("合包")
                        if (relayed > 0) parts.add("P2P 中继 $relayed 块")
                        if (peerId.isNotEmpty()) parts.add("对端 ${peerId.take(8)}")

                        val ts = if (tsMs > 0L) {
                            formatTimestampMs(tsMs)
                        } else {
                            m.optString("timestamp").ifBlank { m.optString("time") }
                        }

                        MeshEventItem(
                            title = "$dirLabel · ${relativePath.ifBlank { "文件" }}",
                            detail = parts.joinToString(" · "),
                            timestamp = ts,
                            kind = direction.ifBlank { m.optString("kind", "transfer") },
                        )
                    } else {
                        val title = m.optString("title")
                            .ifBlank { m.optString("message") }
                            .ifBlank { m.optString("summary") }
                            .ifBlank { m.optString("event") }
                            .ifBlank { m.optString("kind", "事件") }
                        val detail = m.optString("detail")
                            .ifBlank { m.optString("file_name") }
                            .ifBlank { m.optString("path") }
                        val ts = m.optString("timestamp")
                            .ifBlank { m.optString("time") }
                        MeshEventItem(
                            title = title,
                            detail = detail,
                            timestamp = ts,
                            kind = m.optString("kind", "info"),
                        )
                    }
                }
                else -> null
            }
        }.toImmutableList()
    }

    @Suppress("UNCHECKED_CAST")
    fun parseSendSummary(data: Any?): String {
        return when (data) {
            is List<*> -> {
                val items = data.filterIsInstance<Map<String, Any?>>()
                if (items.isEmpty()) return "已发送"
                var totalBytes = 0L
                var relayed = 0
                for (m in items) {
                    totalBytes += m.optLong("bytes_transferred", m.optLong("total_size", 0L))
                    relayed += m.optInt("p2p_relayed_chunks", 0)
                }
                val suffix = if (relayed > 0) " · P2P 中继 $relayed 块" else ""
                "已传输 ${items.size} 项（${Formatters.formatBytes(totalBytes)}）$suffix"
            }
            is Map<*, *> -> {
                val m = data as Map<String, Any?>
                m.optString("detail").ifBlank { m.optString("status", "已发送") }
            }
            else -> "已发送"
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun parseBroadcastSummary(data: Any?): String {
        val m = data as? Map<String, Any?> ?: return "已发起广播"
        val peerCount = m.optInt("peer_count", 0)
        val totalLogical = m.optLong("total_logical_bytes", 0L)
        val sourceUploaded = m.optLong("source_bytes_uploaded", 0L)
        val relayed = m.optInt("p2p_relayed_chunks", 0)
        if (peerCount > 0 || totalLogical > 0L || sourceUploaded > 0L || relayed > 0) {
            val parts = ArrayList<String>(4)
            if (peerCount > 0) parts.add("广播至 $peerCount 台")
            if (totalLogical > 0L) parts.add("逻辑 ${Formatters.formatBytes(totalLogical)}")
            if (sourceUploaded > 0L) parts.add("源上传 ${Formatters.formatBytes(sourceUploaded)}")
            if (relayed > 0) parts.add("P2P 中继 $relayed 块")
            return parts.joinToString(" · ")
        }
        return m.optString("detail").ifBlank { m.optString("status", "已发起广播") }
    }

    private fun formatTimestampMs(tsMs: Long): String {
        val sdf = SimpleDateFormat("HH:mm:ss", Locale.US)
        return sdf.format(Date(tsMs))
    }

    @Suppress("UNCHECKED_CAST")
    fun parseRouterStatus(data: Map<String, Any?>): RouterStatus {
        val clients = data.optList("connected_clients").mapNotNull { item ->
            val m = item as? Map<String, Any?> ?: return@mapNotNull null
            val ip = m.optString("ip").trim()
            val label = m.optString("label").trim()
            if (ip.isEmpty() && label.isEmpty()) return@mapNotNull null
            ConnectedClient(
                ip = ip,
                source = m.optString("source", "proxy").trim(),
                label = label,
            )
        }.toImmutableList()

        return RouterStatus(
            proxyRunning = data.optBoolean("proxy_running"),
            pacRunning = data.optBoolean("pac_running"),
            proxyListen = data.optString("proxy_listen", "0.0.0.0:1080"),
            pacListen = data.optString("pac_listen", "0.0.0.0:8088"),
            nodeConfigured = data.optBoolean("node_configured"),
            nodeServer = data.optString("node_server"),
            activeConnections = data.optInt("active_connections", 0),
            totalConnections = data.optLong("total_connections", 0L),
            bytesUp = data.optLong("bytes_up", 0L),
            bytesDown = data.optLong("bytes_down", 0L),
            lastError = data.optString("last_error"),
            recentLogs = data.optList("recent_logs")
                .mapNotNull { it?.toString()?.takeIf(String::isNotBlank) }
                .toImmutableList(),
            connectedClients = clients,
            verseOnlineCount = data.optInt("verse_online_count", 0),
        )
    }

    fun parseNodeTestResult(data: Map<String, Any?>): NodeTestResult = NodeTestResult(
        statusCode = data.optInt("status_code", 0),
        latencyMs = data.optLong("latency_ms", 0L),
        detail = data.optString("detail"),
    )

    fun parsePortalProbeResult(data: Map<String, Any?>): PortalProbeResult = PortalProbeResult(
        online = data.optBoolean("online"),
        captivePortal = data.optBoolean("captive_portal"),
        statusCode = data.optInt("status_code", 0),
        redirectUrl = data.optString("redirect_url"),
        latencyMs = data.optLong("latency_ms", 0L),
    )
}

object NativeEngineClient : EngineClient {
    override val isNativeAvailable: Boolean
        get() = MeshRouterBridge.isNativeLoaded

    override val nativeLoadError: String?
        get() = MeshRouterBridge.loadError

    override fun startMesh(
        deviceName: String,
        dataDir: String,
        receiveDir: String,
        shareDir: String,
        quicPort: Int,
        discoveryPort: Int,
        webPort: Int,
    ): BridgeResult<Unit> = MeshRouterBridge.callJson(
        invoke = {
            MeshRouterBridge.nativeStartMesh(
                deviceName,
                dataDir,
                receiveDir,
                shareDir,
                quicPort,
                discoveryPort,
                webPort,
            )
        },
        decode = { Unit },
    )

    override fun stopMesh(): BridgeResult<Unit> = MeshRouterBridge.callJson(
        invoke = { MeshRouterBridge.nativeStopMesh() },
        decode = { Unit },
    )

    override fun getMeshInfo(): BridgeResult<MeshInfo> = MeshRouterBridge.callJson(
        invoke = { MeshRouterBridge.nativeGetMeshInfo() },
        decode = MeshRouterBridge::parseMeshInfo,
    )

    override fun rotatePairingCode(): BridgeResult<String> = MeshRouterBridge.callJson(
        invoke = { MeshRouterBridge.nativeRotatePairingCode() },
        decode = { it.optString("pairing_code") },
    )

    override fun getMeshPeers(): BridgeResult<MeshPeersSnapshot> = MeshRouterBridge.callJson(
        invoke = { MeshRouterBridge.nativeGetMeshPeers() },
        decode = MeshRouterBridge::parseMeshPeers,
    )

    override fun getMeshEvents(): BridgeResult<ImmutableList<MeshEventItem>> = MeshRouterBridge.callJson(
        invoke = { MeshRouterBridge.nativeGetMeshEvents() },
        decode = MeshRouterBridge::parseMeshEvents,
    )

    override fun pairWith(addr: String, code: String): BridgeResult<Unit> = MeshRouterBridge.callJson(
        invoke = { MeshRouterBridge.nativePairWith(addr, code) },
        decode = { Unit },
    )

    override fun sendPath(addr: String, path: String): BridgeResult<String> = MeshRouterBridge.callJsonRaw(
        invoke = { MeshRouterBridge.nativeSendPath(addr, path) },
        decode = MeshRouterBridge::parseSendSummary,
    )

    override fun broadcastPath(addrsCsv: String, path: String): BridgeResult<String> = MeshRouterBridge.callJsonRaw(
        invoke = { MeshRouterBridge.nativeBroadcastPath(addrsCsv, path) },
        decode = MeshRouterBridge::parseBroadcastSummary,
    )

    override fun startRouter(configJson: String): BridgeResult<Unit> = MeshRouterBridge.callJson(
        invoke = { MeshRouterBridge.nativeStartRouter(configJson) },
        decode = { Unit },
    )

    override fun stopRouter(): BridgeResult<Unit> = MeshRouterBridge.callJson(
        invoke = { MeshRouterBridge.nativeStopRouter() },
        decode = { Unit },
    )

    override fun getRouterStatus(): BridgeResult<RouterStatus> = MeshRouterBridge.callJson(
        invoke = { MeshRouterBridge.nativeGetRouterStatus() },
        decode = MeshRouterBridge::parseRouterStatus,
    )

    override fun testRouterNode(configJson: String): BridgeResult<NodeTestResult> = MeshRouterBridge.callJson(
        invoke = { MeshRouterBridge.nativeTestRouterNode(configJson) },
        decode = MeshRouterBridge::parseNodeTestResult,
    )

    override fun probePortal(probeUrl: String): BridgeResult<PortalProbeResult> = MeshRouterBridge.callJson(
        invoke = { MeshRouterBridge.nativeProbePortal(probeUrl) },
        decode = MeshRouterBridge::parsePortalProbeResult,
    )
}
