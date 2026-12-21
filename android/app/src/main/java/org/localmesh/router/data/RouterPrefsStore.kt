package org.localmesh.router.data

import android.content.Context
import android.os.Build
import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import org.localmesh.router.core.RouterNodeConfig
import org.localmesh.router.core.RoutingMode
import org.localmesh.router.core.SubscriptionFetcher
import org.localmesh.router.core.VlessParser

@Immutable
data class SavedAppSettings(
    val deviceName: String = "LocalMesh-Android",
    val proxyPort: Int = DEFAULT_PROXY_PORT,
    val pacPort: Int = DEFAULT_PAC_PORT,
    val quicPort: Int = DEFAULT_QUIC_PORT,
    val discoveryPort: Int = DEFAULT_DISCOVERY_PORT,
    val webPort: Int = DEFAULT_WEB_PORT,
    val portalProbeUrl: String = DEFAULT_PORTAL_PROBE_URL,
    val portalKeepAliveEnabled: Boolean = true,
    val routingMode: RoutingMode = RoutingMode.FOREIGN_APPS,
    val blockAds: Boolean = false,
    val customRules: String = "",
    val subscriptionUrl: String = "",
    val subscriptionSummary: String = "",
    val subscriptionNodes: ImmutableList<RouterNodeConfig> = persistentListOf(),
    val hotspotSsid: String = "",
    val hotspotPass: String = "",
    val node: RouterNodeConfig = RouterNodeConfig(),
) {
    val proxyListen: String get() = "0.0.0.0:$proxyPort"
    val pacListen: String get() = "0.0.0.0:$pacPort"
    val portalHost: String? get() = VlessParser.extractHostFromUrl(portalProbeUrl)

    fun toRouterConfigJson(appApkPath: String? = null): String =
        VlessParser.toRouterConfigJson(
            proxyListen = proxyListen,
            pacListen = pacListen,
            node = node.takeIf { it.isConfigured() },
            routingMode = routingMode,
            blockAds = blockAds,
            customRules = customRules,
            portalHost = portalHost,
            appApkPath = appApkPath,
        )

    companion object {
        const val DEFAULT_PROXY_PORT = 1080
        const val DEFAULT_PAC_PORT = 8088
        const val DEFAULT_QUIC_PORT = 7777
        const val DEFAULT_DISCOVERY_PORT = 7778
        const val DEFAULT_WEB_PORT = 7788
        const val DEFAULT_PORTAL_PROBE_URL = "http://connect.rom.miui.com/generate_204"
    }
}

interface RouterConfigStore {
    fun load(): SavedAppSettings
    fun save(settings: SavedAppSettings)
    fun saveNode(node: RouterNodeConfig)
    fun savePortalSettings(probeUrl: String, keepAliveEnabled: Boolean)
    fun saveRoutingSettings(mode: RoutingMode, blockAds: Boolean, customRules: String)
    fun saveSubscription(url: String, summary: String, nodes: List<RouterNodeConfig>)
    fun saveHotspotCredentials(ssid: String, pass: String)
}

/**
 * Local `MODE_PRIVATE` SharedPreferences store for node credentials, port bindings,
 * and campus portal keep-alive preferences. Zero cloud sync, `allowBackup="false"`.
 */
class RouterPrefsStore(context: Context) : RouterConfigStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun load(): SavedAppSettings {
        val defaultName = Build.MODEL?.takeIf { it.isNotBlank() } ?: "LocalMesh-Android"
        val node = RouterNodeConfig(
            server = prefs.getString(KEY_SERVER, "").orEmpty(),
            port = prefs.getInt(KEY_NODE_PORT, 443).coerceIn(1, 65535),
            uuid = prefs.getString(KEY_UUID, "").orEmpty(),
            sni = prefs.getString(KEY_SNI, "").orEmpty(),
            pubkey = prefs.getString(KEY_PUBKEY, "").orEmpty(),
            shortId = prefs.getString(KEY_SHORT_ID, "").orEmpty(),
            xhttpHost = prefs.getString(KEY_XHTTP_HOST, "").orEmpty(),
            xhttpPath = prefs.getString(KEY_XHTTP_PATH, "/").orEmpty().ifBlank { "/" },
            remark = prefs.getString(KEY_REMARK, "").orEmpty(),
        )
        return SavedAppSettings(
            deviceName = prefs.getString(KEY_DEVICE_NAME, defaultName).orEmpty().ifBlank { defaultName },
            proxyPort = prefs.getInt(KEY_PROXY_PORT, SavedAppSettings.DEFAULT_PROXY_PORT),
            pacPort = prefs.getInt(KEY_PAC_PORT, SavedAppSettings.DEFAULT_PAC_PORT),
            quicPort = prefs.getInt(KEY_QUIC_PORT, SavedAppSettings.DEFAULT_QUIC_PORT),
            discoveryPort = prefs.getInt(KEY_DISCOVERY_PORT, SavedAppSettings.DEFAULT_DISCOVERY_PORT),
            webPort = prefs.getInt(KEY_WEB_PORT, SavedAppSettings.DEFAULT_WEB_PORT),
            portalProbeUrl = prefs.getString(
                KEY_PORTAL_URL,
                SavedAppSettings.DEFAULT_PORTAL_PROBE_URL,
            ).orEmpty().ifBlank { SavedAppSettings.DEFAULT_PORTAL_PROBE_URL },
            portalKeepAliveEnabled = prefs.getBoolean(KEY_PORTAL_KEEPALIVE, true),
            routingMode = RoutingMode.fromKey(prefs.getString(KEY_ROUTING_MODE, RoutingMode.FOREIGN_APPS.key)),
            blockAds = prefs.getBoolean(KEY_BLOCK_ADS, false),
            customRules = prefs.getString(KEY_CUSTOM_RULES, "").orEmpty(),
            subscriptionUrl = prefs.getString(KEY_SUB_URL, "").orEmpty(),
            subscriptionSummary = prefs.getString(KEY_SUB_SUMMARY, "").orEmpty(),
            subscriptionNodes = SubscriptionFetcher.decodeNodesJson(prefs.getString(KEY_SUB_NODES, "").orEmpty()),
            hotspotSsid = prefs.getString(KEY_HOTSPOT_SSID, "").orEmpty(),
            hotspotPass = prefs.getString(KEY_HOTSPOT_PASS, "").orEmpty(),
            node = node,
        )
    }

    override fun save(settings: SavedAppSettings) {
        prefs.edit()
            .putString(KEY_DEVICE_NAME, settings.deviceName.trim())
            .putInt(KEY_PROXY_PORT, settings.proxyPort)
            .putInt(KEY_PAC_PORT, settings.pacPort)
            .putInt(KEY_QUIC_PORT, settings.quicPort)
            .putInt(KEY_DISCOVERY_PORT, settings.discoveryPort)
            .putInt(KEY_WEB_PORT, settings.webPort)
            .putString(KEY_PORTAL_URL, settings.portalProbeUrl.trim())
            .putBoolean(KEY_PORTAL_KEEPALIVE, settings.portalKeepAliveEnabled)
            .putString(KEY_ROUTING_MODE, settings.routingMode.key)
            .putBoolean(KEY_BLOCK_ADS, settings.blockAds)
            .putString(KEY_CUSTOM_RULES, settings.customRules.trim())
            .putString(KEY_SUB_URL, settings.subscriptionUrl.trim())
            .putString(KEY_SUB_SUMMARY, settings.subscriptionSummary.trim())
            .putString(KEY_SUB_NODES, SubscriptionFetcher.encodeNodesJson(settings.subscriptionNodes))
            .putString(KEY_HOTSPOT_SSID, settings.hotspotSsid.trim())
            .putString(KEY_HOTSPOT_PASS, settings.hotspotPass)
            .putString(KEY_SERVER, settings.node.server.trim())
            .putInt(KEY_NODE_PORT, settings.node.port)
            .putString(KEY_UUID, settings.node.uuid.trim())
            .putString(KEY_SNI, settings.node.sni.trim())
            .putString(KEY_PUBKEY, settings.node.pubkey.trim())
            .putString(KEY_SHORT_ID, settings.node.shortId.trim())
            .putString(KEY_XHTTP_HOST, settings.node.xhttpHost.trim())
            .putString(KEY_XHTTP_PATH, RouterNodeConfig.normalizePath(settings.node.xhttpPath))
            .putString(KEY_REMARK, settings.node.remark.trim())
            .apply()
    }

    override fun saveNode(node: RouterNodeConfig) {
        prefs.edit()
            .putString(KEY_SERVER, node.server.trim())
            .putInt(KEY_NODE_PORT, node.port)
            .putString(KEY_UUID, node.uuid.trim())
            .putString(KEY_SNI, node.sni.trim())
            .putString(KEY_PUBKEY, node.pubkey.trim())
            .putString(KEY_SHORT_ID, node.shortId.trim())
            .putString(KEY_XHTTP_HOST, node.xhttpHost.trim())
            .putString(KEY_XHTTP_PATH, RouterNodeConfig.normalizePath(node.xhttpPath))
            .putString(KEY_REMARK, node.remark.trim())
            .apply()
    }

    override fun savePortalSettings(probeUrl: String, keepAliveEnabled: Boolean) {
        prefs.edit()
            .putString(KEY_PORTAL_URL, probeUrl.trim())
            .putBoolean(KEY_PORTAL_KEEPALIVE, keepAliveEnabled)
            .apply()
    }

    override fun saveRoutingSettings(mode: RoutingMode, blockAds: Boolean, customRules: String) {
        prefs.edit()
            .putString(KEY_ROUTING_MODE, mode.key)
            .putBoolean(KEY_BLOCK_ADS, blockAds)
            .putString(KEY_CUSTOM_RULES, customRules.trim())
            .apply()
    }

    override fun saveSubscription(url: String, summary: String, nodes: List<RouterNodeConfig>) {
        prefs.edit()
            .putString(KEY_SUB_URL, url.trim())
            .putString(KEY_SUB_SUMMARY, summary.trim())
            .putString(KEY_SUB_NODES, SubscriptionFetcher.encodeNodesJson(nodes))
            .apply()
    }

    override fun saveHotspotCredentials(ssid: String, pass: String) {
        prefs.edit()
            .putString(KEY_HOTSPOT_SSID, ssid.trim())
            .putString(KEY_HOTSPOT_PASS, pass)
            .apply()
    }

    companion object {
        private const val PREFS_NAME = "localmesh_router_prefs"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_PROXY_PORT = "proxy_port"
        private const val KEY_PAC_PORT = "pac_port"
        private const val KEY_QUIC_PORT = "quic_port"
        private const val KEY_DISCOVERY_PORT = "discovery_port"
        private const val KEY_WEB_PORT = "web_port"
        private const val KEY_PORTAL_URL = "portal_url"
        private const val KEY_PORTAL_KEEPALIVE = "portal_keepalive"
        private const val KEY_ROUTING_MODE = "routing_mode"
        private const val KEY_BLOCK_ADS = "block_ads"
        private const val KEY_CUSTOM_RULES = "custom_rules"
        private const val KEY_SUB_URL = "sub_url"
        private const val KEY_SUB_SUMMARY = "sub_summary"
        private const val KEY_SUB_NODES = "sub_nodes"
        private const val KEY_HOTSPOT_SSID = "hotspot_ssid"
        private const val KEY_HOTSPOT_PASS = "hotspot_pass"
        private const val KEY_SERVER = "node_server"
        private const val KEY_NODE_PORT = "node_port"
        private const val KEY_UUID = "node_uuid"
        private const val KEY_SNI = "node_sni"
        private const val KEY_PUBKEY = "node_pubkey"
        private const val KEY_SHORT_ID = "node_short_id"
        private const val KEY_XHTTP_HOST = "node_xhttp_host"
        private const val KEY_XHTTP_PATH = "node_xhttp_path"
        private const val KEY_REMARK = "node_remark"
    }
}
