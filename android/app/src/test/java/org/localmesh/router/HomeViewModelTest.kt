package org.localmesh.router

import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.localmesh.router.bridge.BridgeResult
import org.localmesh.router.bridge.EngineClient
import org.localmesh.router.bridge.MeshEventItem
import org.localmesh.router.bridge.MeshInfo
import org.localmesh.router.bridge.MeshPeersSnapshot
import org.localmesh.router.bridge.NodeTestResult
import org.localmesh.router.bridge.PortalProbeResult
import org.localmesh.router.bridge.RouterStatus
import org.localmesh.router.core.NetworkSnapshot
import org.localmesh.router.core.NicAddress
import org.localmesh.router.core.NicRole
import org.localmesh.router.core.RouterNodeConfig
import org.localmesh.router.core.RoutingMode
import org.localmesh.router.core.SubscriptionParseResult
import org.localmesh.router.data.RouterConfigStore
import org.localmesh.router.data.SavedAppSettings
import org.localmesh.router.feature.home.HomeViewModel
import org.localmesh.router.feature.home.MainTab
import java.io.File

class HomeViewModelTest {

    private class FakeConfigStore(var current: SavedAppSettings = SavedAppSettings()) : RouterConfigStore {
        override fun load(): SavedAppSettings = current
        override fun save(settings: SavedAppSettings) { current = settings }
        override fun saveNode(node: RouterNodeConfig) { current = current.copy(node = node) }
        override fun savePortalSettings(probeUrl: String, keepAliveEnabled: Boolean) {
            current = current.copy(portalProbeUrl = probeUrl, portalKeepAliveEnabled = keepAliveEnabled)
        }
        override fun saveRoutingSettings(mode: RoutingMode, blockAds: Boolean, customRules: String) {
            current = current.copy(routingMode = mode, blockAds = blockAds, customRules = customRules)
        }
        override fun saveSubscription(url: String, summary: String, nodes: List<RouterNodeConfig>) {
            current = current.copy(
                subscriptionUrl = url,
                subscriptionSummary = summary,
                subscriptionNodes = kotlinx.collections.immutable.persistentListOf<RouterNodeConfig>().addingAll(nodes),
            )
        }
        override fun saveHotspotCredentials(ssid: String, pass: String) {
            current = current.copy(hotspotSsid = ssid, hotspotPass = pass)
        }
    }

    private class FakeEngineClient : EngineClient {
        override val isNativeAvailable: Boolean = true
        override val nativeLoadError: String? = null
        var lastSendTarget: String? = null
        var lastBroadcastTargets: String? = null

        override fun startMesh(
            deviceName: String,
            dataDir: String,
            receiveDir: String,
            shareDir: String,
            quicPort: Int,
            discoveryPort: Int,
            webPort: Int,
        ): BridgeResult<Unit> = BridgeResult.Ok(Unit)

        override fun stopMesh(): BridgeResult<Unit> = BridgeResult.Ok(Unit)
        override fun getMeshInfo(): BridgeResult<MeshInfo> =
            BridgeResult.Ok(MeshInfo(running = true, shortId = "abc123", pairingCode = "123456"))

        override fun rotatePairingCode(): BridgeResult<String> = BridgeResult.Ok("654321")
        override fun getMeshPeers(): BridgeResult<MeshPeersSnapshot> = BridgeResult.Ok(MeshPeersSnapshot())
        override fun getMeshEvents(): BridgeResult<ImmutableList<MeshEventItem>> = BridgeResult.Ok(persistentListOf())
        override fun pairWith(addr: String, code: String): BridgeResult<Unit> = BridgeResult.Ok(Unit)
        override fun sendPath(addr: String, path: String): BridgeResult<String> {
            lastSendTarget = addr
            return BridgeResult.Ok("sent")
        }

        override fun broadcastPath(addrsCsv: String, path: String): BridgeResult<String> {
            lastBroadcastTargets = addrsCsv
            return BridgeResult.Ok("broadcast")
        }

        override fun startRouter(configJson: String): BridgeResult<Unit> = BridgeResult.Ok(Unit)
        override fun stopRouter(): BridgeResult<Unit> = BridgeResult.Ok(Unit)
        override fun getRouterStatus(): BridgeResult<RouterStatus> =
            BridgeResult.Ok(RouterStatus(proxyRunning = true, pacRunning = true))

        override fun testRouterNode(configJson: String): BridgeResult<NodeTestResult> =
            BridgeResult.Ok(NodeTestResult(statusCode = 204, latencyMs = 88L, detail = "ok"))

        override fun probePortal(probeUrl: String): BridgeResult<PortalProbeResult> =
            BridgeResult.Ok(PortalProbeResult(online = true, captivePortal = false, statusCode = 204, latencyMs = 21L))
    }

    @Test
    fun parseAndSaveVlessNodePersistsLocally() {
        val store = FakeConfigStore()
        val engine = FakeEngineClient()
        val vm = HomeViewModel(
            engineClient = engine,
            configStore = store,
            networkProvider = {
                NetworkSnapshot(
                    persistentListOf(NicAddress("ap0", "192.168.43.1", NicRole.HOTSPOT_AP))
                )
            },
            ioDispatcher = Dispatchers.Unconfined,
        )

        vm.selectTab(MainTab.NODE_PORTAL)
        assertEquals(MainTab.NODE_PORTAL, vm.uiState.value.selectedTab)

        vm.updateRawImport(
            "vless://uuid-123@node.test:443?security=reality&sni=example.com&pbk=pk1&sid=01&type=xhttp&path=%2Fx#Main"
        )
        vm.parseAndFillNode()
        assertEquals("node.test", vm.uiState.value.nodeEditor.server)
        assertEquals("/x", vm.uiState.value.nodeEditor.xhttpPath)

        val saved = vm.saveNodeConfig()
        assertTrue(saved)
        assertEquals("node.test", store.current.node.server)
        assertEquals("uuid-123", store.current.node.uuid)
    }

    @Test
    fun peerSelectionAndCleanupWork() = runBlocking {
        val store = FakeConfigStore()
        val engine = FakeEngineClient()
        val vm = HomeViewModel(
            engineClient = engine,
            configStore = store,
            networkProvider = { NetworkSnapshot() },
            ioDispatcher = Dispatchers.Unconfined,
            customScope = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined),
        )

        vm.togglePeerSelection("192.168.43.10:7777")
        vm.togglePeerSelection("192.168.43.11:7777")
        assertEquals(2, vm.uiState.value.selectedPeerAddrs.size)

        val tmpDir = File(System.getProperty("java.io.tmpdir"), "lmr_test_${System.nanoTime()}").apply { mkdirs() }
        val tmpFile = File(tmpDir, "sample.txt").apply { writeText("hello") }
        assertTrue(tmpFile.exists())

        vm.sendTempFilesToSelectedPeers(listOf(tmpFile), tmpDir)
        assertEquals("192.168.43.10:7777,192.168.43.11:7777", engine.lastBroadcastTargets)
        assertFalse(tmpDir.exists())
    }

    @Test
    fun rotatePairingAndPortalProbeUpdateState() {
        val store = FakeConfigStore()
        val engine = FakeEngineClient()
        val vm = HomeViewModel(
            engineClient = engine,
            configStore = store,
            networkProvider = { NetworkSnapshot() },
            ioDispatcher = Dispatchers.Unconfined,
            customScope = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined),
        )

        vm.rotatePairingCode()
        assertEquals("654321", vm.uiState.value.meshInfo.pairingCode)

        vm.probePortalNow()
        assertEquals(204, vm.uiState.value.lastPortalProbe?.statusCode)
        assertTrue(vm.uiState.value.lastPortalProbe?.online == true)
    }

    @Test
    fun routingModeAdBlockAndCustomRulesPersistAndNotify() {
        val store = FakeConfigStore()
        val engine = FakeEngineClient()
        val vm = HomeViewModel(
            engineClient = engine,
            configStore = store,
            networkProvider = { NetworkSnapshot() },
            ioDispatcher = Dispatchers.Unconfined,
            customScope = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined),
        )

        var reloads = 0
        vm.setRoutingMode(RoutingMode.GLOBAL) { reloads++ }
        assertEquals(RoutingMode.GLOBAL, store.current.routingMode)
        assertEquals(1, reloads)

        vm.setBlockAds(true) { reloads++ }
        assertTrue(store.current.blockAds)
        assertEquals(2, reloads)

        vm.toggleCustomRulesExpanded()
        assertTrue(vm.uiState.value.customRulesExpanded)
        vm.updateCustomRulesInput("  DIRECT:zju.edu.cn\nPROXY:claude.ai  ")
        vm.saveCustomRules { reloads++ }
        assertEquals("DIRECT:zju.edu.cn\nPROXY:claude.ai", store.current.customRules)
        assertEquals(3, reloads)
        assertTrue(store.current.toRouterConfigJson().contains("\"routing_mode\":\"global\""))
        assertTrue(store.current.toRouterConfigJson().contains("\"portal_host\":\"connect.rom.miui.com\""))
    }

    @Test
    fun fetchSubscriptionAndSelectNodeUpdatesConfigAndTriggersReload() {
        val store = FakeConfigStore()
        val engine = FakeEngineClient()
        val sampleNode = RouterNodeConfig(
            server = "jp.example.com",
            port = 443,
            uuid = "1111-2222",
            sni = "jp.cdn.test",
            pubkey = "pk",
            remark = "日本6-Gemini",
        )
        val vm = HomeViewModel(
            engineClient = engine,
            configStore = store,
            networkProvider = { NetworkSnapshot() },
            subscriptionFetcher = {
                BridgeResult.Ok(
                    SubscriptionParseResult(
                        nodes = persistentListOf(sampleNode),
                        summaryLines = persistentListOf("剩余流量：100 GB"),
                        totalLines = 3,
                        skippedUnsupported = 2,
                    )
                )
            },
            ioDispatcher = Dispatchers.Unconfined,
            customScope = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined),
        )

        assertEquals(RoutingMode.FOREIGN_APPS, vm.uiState.value.settings.routingMode)
        vm.updateSubscriptionUrl("https://sub.example.com/list")
        vm.fetchSubscription()
        assertEquals(1, vm.uiState.value.subscriptionNodes.size)
        assertEquals("剩余流量：100 GB", vm.uiState.value.subscriptionSummary)

        var reloaded = false
        vm.selectSubscriptionNode(sampleNode) { reloaded = true }
        assertTrue(reloaded)
        assertEquals("jp.example.com", store.current.node.server)
        assertEquals("日本6-Gemini", vm.uiState.value.nodeEditor.remark)
    }

    @Test
    fun inviteDialogAndHotspotCredentialsPersistLocally() {
        val store = FakeConfigStore()
        val vm = HomeViewModel(
            engineClient = FakeEngineClient(),
            configStore = store,
            networkProvider = { NetworkSnapshot() },
            ioDispatcher = Dispatchers.Unconfined,
            customScope = kotlinx.coroutines.CoroutineScope(Dispatchers.Unconfined),
        )

        vm.openInviteDialog()
        assertTrue(vm.uiState.value.showInviteDialog)
        vm.updateHotspotSsidInput("  LocalMesh-5G  ")
        vm.updateHotspotPassInput("pass;1234")
        vm.saveHotspotCredentials()
        assertEquals("LocalMesh-5G", store.current.hotspotSsid)
        assertEquals("pass;1234", store.current.hotspotPass)
        vm.dismissInviteDialog()
        assertFalse(vm.uiState.value.showInviteDialog)
    }
}
