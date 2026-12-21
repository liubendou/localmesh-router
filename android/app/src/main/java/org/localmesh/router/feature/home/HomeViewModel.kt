package org.localmesh.router.feature.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.localmesh.router.bridge.BridgeResult
import org.localmesh.router.bridge.EngineClient
import org.localmesh.router.bridge.NativeEngineClient
import org.localmesh.router.core.Formatters
import org.localmesh.router.core.NetworkInspector
import org.localmesh.router.core.NetworkSnapshot
import org.localmesh.router.core.ReceivedFileItem
import org.localmesh.router.core.RouterNodeConfig
import org.localmesh.router.core.RoutingMode
import org.localmesh.router.core.SubscriptionFetcher
import org.localmesh.router.core.SubscriptionParseResult
import org.localmesh.router.core.VlessParseResult
import org.localmesh.router.core.VlessParser
import org.localmesh.router.data.RouterConfigStore
import org.localmesh.router.data.SavedAppSettings
import org.localmesh.router.service.ServiceRuntimeState
import java.io.File

class HomeViewModel(
    private val engineClient: EngineClient = NativeEngineClient,
    private val configStore: RouterConfigStore,
    private val networkProvider: () -> NetworkSnapshot = NetworkInspector::snapshot,
    private val subscriptionFetcher: (String) -> BridgeResult<SubscriptionParseResult> = SubscriptionFetcher::fetch,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val customScope: CoroutineScope? = null,
) : ViewModel() {

    private val workScope: CoroutineScope
        get() = customScope ?: viewModelScope

    private val initialSettings = configStore.load()

    private val _uiState = MutableStateFlow(
        HomeUiState(
            isNativeAvailable = engineClient.isNativeAvailable,
            nativeLoadError = engineClient.nativeLoadError,
            settings = initialSettings,
            nodeEditor = initialSettings.node.toEditorState(),
            subscriptionUrlInput = initialSettings.subscriptionUrl,
            subscriptionSummary = initialSettings.subscriptionSummary,
            subscriptionNodes = initialSettings.subscriptionNodes,
            portalUrlInput = initialSettings.portalProbeUrl,
            customRulesInput = initialSettings.customRules,
            hotspotSsidInput = initialSettings.hotspotSsid,
            hotspotPassInput = initialSettings.hotspotPass,
        )
    )
    val uiState: StateFlow<HomeUiState> = _uiState.asStateFlow()

    fun selectTab(tab: MainTab) {
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun applyServiceRuntimeState(runtime: ServiceRuntimeState) {
        _uiState.update {
            it.copy(
                isServiceRunning = runtime.isServiceRunning,
                isBusy = runtime.isBusy,
                lastError = runtime.lastError ?: it.lastError,
                lastPortalProbe = runtime.lastPortalProbe ?: it.lastPortalProbe,
                lastPortalProbeTimeMs = maxOf(runtime.lastPortalProbeTimeMs, it.lastPortalProbeTimeMs),
                keepAliveActive = runtime.keepAliveActive,
            )
        }
    }

    fun refreshSnapshot() {
        workScope.launch {
            try {
                val snap = withContext(ioDispatcher) {
                    val net = networkProvider()
                    val meshInfo = (engineClient.getMeshInfo() as? BridgeResult.Ok)?.value
                    val peers = (engineClient.getMeshPeers() as? BridgeResult.Ok)?.value
                    val events = (engineClient.getMeshEvents() as? BridgeResult.Ok)?.value
                    val router = (engineClient.getRouterStatus() as? BridgeResult.Ok)?.value
                    RefreshPayload(net, meshInfo, peers, events, router)
                }
                _uiState.update { current ->
                    val newMesh = snap.meshInfo ?: current.meshInfo
                    val newRouter = snap.routerStatus ?: current.routerStatus
                    val inferredRunning = current.isServiceRunning ||
                        newMesh.running || newRouter.proxyRunning || newRouter.pacRunning
                    current.copy(
                        network = snap.network,
                        meshInfo = newMesh,
                        routerStatus = newRouter,
                        discoveredPeers = snap.peers?.discovered ?: current.discoveredPeers,
                        trustedPeers = snap.peers?.trusted ?: current.trustedPeers,
                        meshEvents = snap.events ?: current.meshEvents,
                        isServiceRunning = inferredRunning,
                        isNativeAvailable = engineClient.isNativeAvailable,
                        nativeLoadError = engineClient.nativeLoadError,
                    )
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
            }
        }
    }

    fun updateRawImport(text: String) {
        _uiState.update { it.copy(nodeEditor = it.nodeEditor.copy(rawImportInput = text)) }
    }

    fun updateSubscriptionUrl(url: String) {
        _uiState.update { it.copy(subscriptionUrlInput = url) }
    }

    fun fetchSubscription() {
        val url = _uiState.value.subscriptionUrlInput.trim()
        if (!SubscriptionFetcher.isStrictHttpsUrl(url)) {
            showMessage("请输入有效的 https:// 订阅链接")
            return
        }
        _uiState.update { it.copy(isFetchingSubscription = true, lastError = null) }
        workScope.launch {
            try {
                when (val res = withContext(ioDispatcher) { subscriptionFetcher(url) }) {
                    is BridgeResult.Ok -> {
                        val parsed = res.value
                        val summary = parsed.summaryLines.joinToString(" · ")
                        configStore.saveSubscription(url, summary, parsed.nodes)
                        val skipNote = if (parsed.skippedUnsupported > 0) "（已跳过 ${parsed.skippedUnsupported} 条非 XHTTP/REALITY 节点）" else ""
                        _uiState.update { current ->
                            current.copy(
                                isFetchingSubscription = false,
                                subscriptionSummary = summary,
                                subscriptionNodes = parsed.nodes,
                                settings = current.settings.copy(
                                    subscriptionUrl = url,
                                    subscriptionSummary = summary,
                                    subscriptionNodes = parsed.nodes,
                                ),
                                snackbarMessage = "已解析 ${parsed.nodes.size} 个可用节点$skipNote",
                            )
                        }
                    }
                    is BridgeResult.Err -> {
                        _uiState.update {
                            it.copy(
                                isFetchingSubscription = false,
                                lastError = res.message,
                                snackbarMessage = res.message,
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _uiState.update {
                    it.copy(
                        isFetchingSubscription = false,
                        snackbarMessage = "拉取订阅异常：${e.message ?: "未知错误"}",
                    )
                }
            }
        }
    }

    fun selectSubscriptionNode(node: RouterNodeConfig, onSelected: () -> Unit = {}) {
        configStore.saveNode(node)
        _uiState.update { current ->
            current.copy(
                settings = current.settings.copy(node = node),
                nodeEditor = node.toEditorState(rawInput = current.nodeEditor.rawImportInput),
                snackbarMessage = "已切换节点：${node.remark.ifBlank { "${node.server}:${node.port}" }}",
                lastError = null,
            )
        }
        onSelected()
    }

    fun updateNodeEditor(transform: (NodeEditorState) -> NodeEditorState) {
        _uiState.update { it.copy(nodeEditor = transform(it.nodeEditor)) }
    }

    fun parseAndFillNode() {
        val raw = _uiState.value.nodeEditor.rawImportInput
        when (val result = VlessParser.parse(raw)) {
            is VlessParseResult.Success -> {
                val node = result.node
                _uiState.update { current ->
                    val nextSettings = if (result.routingMode != null || result.blockAds != null || result.customRules != null) {
                        val mode = result.routingMode ?: current.settings.routingMode
                        val ads = result.blockAds ?: current.settings.blockAds
                        val rules = result.customRules ?: current.settings.customRules
                        configStore.saveRoutingSettings(mode, ads, rules)
                        current.settings.copy(
                            routingMode = mode,
                            blockAds = ads,
                            customRules = rules,
                        )
                    } else {
                        current.settings
                    }
                    current.copy(
                        settings = nextSettings,
                        customRulesInput = nextSettings.customRules,
                        nodeEditor = node.toEditorState(rawInput = raw),
                        snackbarMessage = "解析成功：${node.remark.ifBlank { "${node.server}:${node.port}" }}，请点击「保存并热重载」生效",
                        lastError = null,
                    )
                }
            }
            is VlessParseResult.Failure -> {
                _uiState.update {
                    it.copy(snackbarMessage = result.reason, lastError = result.reason)
                }
            }
        }
    }

    fun saveNodeConfig(onSaved: (() -> Unit)? = null): Boolean {
        val editor = _uiState.value.nodeEditor
        val portNum = editor.port.trim().toIntOrNull()
        if (editor.server.isBlank()) {
            showMessage("服务器地址不能为空")
            return false
        }
        if (portNum == null || portNum !in 1..65535) {
            showMessage("端口必须是 1-65535 的整数")
            return false
        }
        if (editor.uuid.isBlank()) {
            showMessage("UUID 不能为空")
            return false
        }
        val node = RouterNodeConfig(
            server = editor.server.trim(),
            port = portNum,
            uuid = editor.uuid.trim(),
            sni = editor.sni.trim(),
            pubkey = editor.pubkey.trim(),
            shortId = editor.shortId.trim(),
            xhttpHost = editor.xhttpHost.trim(),
            xhttpPath = RouterNodeConfig.normalizePath(editor.xhttpPath),
            remark = editor.remark.trim(),
        )
        configStore.saveNode(node)
        _uiState.update { current ->
            current.copy(
                settings = current.settings.copy(node = node),
                nodeEditor = node.toEditorState(rawInput = current.nodeEditor.rawImportInput),
                snackbarMessage = "节点配置已保存（MODE_PRIVATE 本地加密域）",
                lastError = null,
            )
        }
        onSaved?.invoke()
        return true
    }

    fun testCurrentNode() {
        val current = _uiState.value
        val candidateNode = buildCandidateNodeOrNull(current.nodeEditor) ?: current.settings.node
        if (!candidateNode.isConfigured()) {
            showMessage("请先在「节点保活」配置有效的 VLESS REALITY 节点")
            return
        }
        val cfgJson = VlessParser.toRouterConfigJson(
            proxyListen = current.settings.proxyListen,
            pacListen = current.settings.pacListen,
            node = candidateNode,
        )
        _uiState.update { it.copy(isTestingNode = true, lastError = null) }
        workScope.launch {
            try {
                val res = withContext(ioDispatcher) { engineClient.testRouterNode(cfgJson) }
                when (res) {
                    is BridgeResult.Ok -> {
                        val r = res.value
                        _uiState.update {
                            it.copy(
                                isTestingNode = false,
                                lastNodeTest = r,
                                snackbarMessage = "节点测速：HTTP ${r.statusCode} · ${r.latencyMs} ms",
                            )
                        }
                    }
                    is BridgeResult.Err -> {
                        _uiState.update {
                            it.copy(
                                isTestingNode = false,
                                lastError = res.message,
                                snackbarMessage = "节点测速失败：${res.message}",
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _uiState.update {
                    it.copy(isTestingNode = false, snackbarMessage = "测速异常：${e.message}")
                }
            }
        }
    }

    fun updatePortalUrl(url: String) {
        _uiState.update { it.copy(portalUrlInput = url) }
    }

    fun setRoutingMode(mode: RoutingMode, onUpdated: () -> Unit = {}) {
        val current = _uiState.value.settings
        configStore.saveRoutingSettings(mode, current.blockAds, current.customRules)
        _uiState.update {
            it.copy(
                settings = it.settings.copy(routingMode = mode),
                snackbarMessage = "已切换为「${mode.label}」模式",
            )
        }
        onUpdated()
    }

    fun setBlockAds(enabled: Boolean, onUpdated: () -> Unit = {}) {
        val current = _uiState.value.settings
        configStore.saveRoutingSettings(current.routingMode, enabled, current.customRules)
        _uiState.update {
            it.copy(
                settings = it.settings.copy(blockAds = enabled),
                snackbarMessage = if (enabled) "已开启广告拦截规则" else "已关闭广告拦截规则",
            )
        }
        onUpdated()
    }

    fun updateCustomRulesInput(text: String) {
        _uiState.update { it.copy(customRulesInput = text) }
    }

    fun toggleCustomRulesExpanded() {
        _uiState.update { it.copy(customRulesExpanded = !it.customRulesExpanded) }
    }

    fun saveCustomRules(onUpdated: () -> Unit = {}) {
        val current = _uiState.value
        val cleaned = current.customRulesInput.trim()
        configStore.saveRoutingSettings(current.settings.routingMode, current.settings.blockAds, cleaned)
        _uiState.update {
            it.copy(
                customRulesInput = cleaned,
                settings = it.settings.copy(customRules = cleaned),
                snackbarMessage = "自定义分流规则已保存",
            )
        }
        onUpdated()
    }

    fun setPortalKeepAliveEnabled(enabled: Boolean, onUpdated: () -> Unit = {}) {
        val url = _uiState.value.portalUrlInput.trim()
            .ifBlank { SavedAppSettings.DEFAULT_PORTAL_PROBE_URL }
        configStore.savePortalSettings(url, enabled)
        _uiState.update {
            it.copy(
                portalUrlInput = url,
                settings = it.settings.copy(portalProbeUrl = url, portalKeepAliveEnabled = enabled),
                keepAliveActive = enabled && it.isServiceRunning,
                snackbarMessage = if (enabled) "已开启 30s 校园网门户保活" else "已关闭自动门户保活",
            )
        }
        onUpdated()
    }

    fun probePortalNow() {
        val url = _uiState.value.portalUrlInput.trim()
            .ifBlank { SavedAppSettings.DEFAULT_PORTAL_PROBE_URL }
        configStore.savePortalSettings(url, _uiState.value.settings.portalKeepAliveEnabled)
        _uiState.update {
            it.copy(
                isProbingPortal = true,
                portalUrlInput = url,
                settings = it.settings.copy(portalProbeUrl = url),
            )
        }
        workScope.launch {
            try {
                val res = withContext(ioDispatcher) { engineClient.probePortal(url) }
                when (res) {
                    is BridgeResult.Ok -> {
                        val r = res.value
                        val msg = when {
                            r.captivePortal -> "检测到校园网认证门户（HTTP ${r.statusCode}）"
                            r.online -> "外网连通正常（HTTP ${r.statusCode} · ${r.latencyMs} ms）"
                            else -> "探测未连通（HTTP ${r.statusCode} · ${r.latencyMs} ms）"
                        }
                        _uiState.update {
                            it.copy(
                                isProbingPortal = false,
                                lastPortalProbe = r,
                                lastPortalProbeTimeMs = System.currentTimeMillis(),
                                snackbarMessage = msg,
                            )
                        }
                    }
                    is BridgeResult.Err -> {
                        _uiState.update {
                            it.copy(
                                isProbingPortal = false,
                                lastError = res.message,
                                snackbarMessage = "门户探测失败：${res.message}",
                            )
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _uiState.update {
                    it.copy(isProbingPortal = false, snackbarMessage = "探测异常：${e.message}")
                }
            }
        }
    }

    fun rotatePairingCode() {
        workScope.launch {
            try {
                when (val res = withContext(ioDispatcher) { engineClient.rotatePairingCode() }) {
                    is BridgeResult.Ok -> {
                        _uiState.update {
                            it.copy(
                                meshInfo = it.meshInfo.copy(pairingCode = res.value),
                                snackbarMessage = "配对码已刷新：${res.value}",
                            )
                        }
                    }
                    is BridgeResult.Err -> showMessage("刷新配对码失败：${res.message}")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                showMessage("刷新配对码异常：${e.message}")
            }
        }
    }

    fun updateManualPairAddr(value: String) {
        _uiState.update { it.copy(manualPairAddr = value) }
    }

    fun updateManualPairCode(value: String) {
        _uiState.update { it.copy(manualPairCode = value) }
    }

    fun handleQrScanResult(raw: String) {
        val parsed = Formatters.parsePairingPayload(raw)
        if (parsed != null) {
            _uiState.update {
                it.copy(manualPairAddr = parsed.first, manualPairCode = parsed.second)
            }
            pairWith(parsed.first, parsed.second)
        } else {
            showMessage("未识别到 LocalMesh 配对二维码：$raw")
        }
    }

    fun pairWith(addr: String = _uiState.value.manualPairAddr, code: String = _uiState.value.manualPairCode) {
        val cleanAddr = addr.trim()
        val cleanCode = code.trim()
        if (cleanAddr.isEmpty() || cleanCode.isEmpty()) {
            showMessage("请填写对端地址（IP:端口）与 6 位配对码")
            return
        }
        workScope.launch {
            try {
                when (val res = withContext(ioDispatcher) { engineClient.pairWith(cleanAddr, cleanCode) }) {
                    is BridgeResult.Ok -> {
                        _uiState.update {
                            it.copy(
                                manualPairAddr = "",
                                manualPairCode = "",
                                snackbarMessage = "已成功与 $cleanAddr 建立信任配对",
                            )
                        }
                        refreshSnapshot()
                    }
                    is BridgeResult.Err -> showMessage("配对失败：${res.message}")
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                showMessage("配对异常：${e.message}")
            }
        }
    }

    fun togglePeerSelection(addr: String) {
        if (addr.isBlank()) return
        _uiState.update { current ->
            val next = if (current.selectedPeerAddrs.contains(addr)) {
                current.selectedPeerAddrs.filterNot { it == addr }
            } else {
                current.selectedPeerAddrs + addr
            }
            current.copy(selectedPeerAddrs = next.toImmutableList())
        }
    }

    fun sendTempFilesToSelectedPeers(tempFiles: List<File>, cleanupDir: File) {
        val targets = _uiState.value.selectedPeerAddrs
        if (targets.isEmpty()) {
            cleanupTempDir(cleanupDir)
            showMessage("请先勾选至少 1 台目标设备")
            return
        }
        if (tempFiles.isEmpty()) {
            cleanupTempDir(cleanupDir)
            showMessage("未选中可发送的文件")
            return
        }

        _uiState.update { it.copy(isSendingFiles = true) }
        workScope.launch {
            try {
                val summary = withContext(ioDispatcher) {
                    var okCount = 0
                    val errs = ArrayList<String>()
                    try {
                        for (file in tempFiles) {
                            val res = if (targets.size == 1) {
                                engineClient.sendPath(targets.first(), file.absolutePath)
                            } else {
                                engineClient.broadcastPath(targets.joinToString(","), file.absolutePath)
                            }
                            when (res) {
                                is BridgeResult.Ok -> okCount++
                                is BridgeResult.Err -> errs.add("${file.name}: ${res.message}")
                            }
                        }
                    } finally {
                        cleanupTempDir(cleanupDir)
                    }
                    okCount to errs
                }
                val (okCount, errs) = summary
                val modeLabel = if (targets.size == 1) "QUIC 多流直传" else "1 对 ${targets.size} P2P 接力广播"
                val message = if (errs.isEmpty()) {
                    "$modeLabel 完成：$okCount 个文件已发送（已清理临时缓存）"
                } else {
                    "已发送 $okCount 个，失败 ${errs.size} 个：${errs.first()}"
                }
                _uiState.update { it.copy(isSendingFiles = false, snackbarMessage = message) }
                refreshSnapshot()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                withContext(ioDispatcher) { cleanupTempDir(cleanupDir) }
                _uiState.update {
                    it.copy(isSendingFiles = false, snackbarMessage = "发送文件异常：${e.message}")
                }
            }
        }
    }

    fun showQrModal(title: String, subtitle: String, payload: String) {
        _uiState.update {
            it.copy(qrModal = QrModalData(title = title, subtitle = subtitle, payload = payload))
        }
    }

    fun dismissQrModal() {
        _uiState.update { it.copy(qrModal = null) }
    }

    fun openInviteDialog() {
        _uiState.update { current ->
            current.copy(
                showInviteDialog = true,
                hotspotSsidInput = current.settings.hotspotSsid,
                hotspotPassInput = current.settings.hotspotPass,
            )
        }
    }

    fun dismissInviteDialog() {
        _uiState.update { it.copy(showInviteDialog = false) }
    }

    fun updateHotspotSsidInput(value: String) {
        _uiState.update { it.copy(hotspotSsidInput = value) }
    }

    fun updateHotspotPassInput(value: String) {
        _uiState.update { it.copy(hotspotPassInput = value) }
    }

    fun saveHotspotCredentials() {
        val current = _uiState.value
        val ssid = current.hotspotSsidInput.trim()
        val pass = current.hotspotPassInput
        if (ssid.isEmpty()) {
            showMessage("请先填写热点名称（SSID）")
            return
        }
        configStore.saveHotspotCredentials(ssid, pass)
        _uiState.update {
            it.copy(
                hotspotSsidInput = ssid,
                settings = it.settings.copy(hotspotSsid = ssid, hotspotPass = pass),
                snackbarMessage = "已保存热点凭证并生成 Wi-Fi 扫码卡片",
            )
        }
    }

    fun showMessage(message: String) {
        _uiState.update { it.copy(snackbarMessage = message) }
    }

    fun consumeSnackbar() {
        _uiState.update { it.copy(snackbarMessage = null) }
    }

    fun updateReceivedFiles(files: kotlinx.collections.immutable.ImmutableList<ReceivedFileItem>) {
        _uiState.update { it.copy(receivedFiles = files) }
    }

    private fun buildCandidateNodeOrNull(editor: NodeEditorState): RouterNodeConfig? {
        val port = editor.port.trim().toIntOrNull() ?: return null
        if (editor.server.isBlank() || editor.uuid.isBlank() || port !in 1..65535) return null
        return RouterNodeConfig(
            server = editor.server.trim(),
            port = port,
            uuid = editor.uuid.trim(),
            sni = editor.sni.trim(),
            pubkey = editor.pubkey.trim(),
            shortId = editor.shortId.trim(),
            xhttpHost = editor.xhttpHost.trim(),
            xhttpPath = RouterNodeConfig.normalizePath(editor.xhttpPath),
            remark = editor.remark.trim(),
        )
    }

    private fun cleanupTempDir(dir: File) {
        runCatching {
            if (dir.exists()) {
                dir.deleteRecursively()
            }
        }
    }

    private fun RouterNodeConfig.toEditorState(rawInput: String = ""): NodeEditorState =
        NodeEditorState(
            rawImportInput = rawInput,
            server = server,
            port = port.toString(),
            uuid = uuid,
            sni = sni,
            pubkey = pubkey,
            shortId = shortId,
            xhttpHost = xhttpHost,
            xhttpPath = xhttpPath,
            remark = remark,
        )

    private data class RefreshPayload(
        val network: NetworkSnapshot,
        val meshInfo: org.localmesh.router.bridge.MeshInfo?,
        val peers: org.localmesh.router.bridge.MeshPeersSnapshot?,
        val events: kotlinx.collections.immutable.ImmutableList<org.localmesh.router.bridge.MeshEventItem>?,
        val routerStatus: org.localmesh.router.bridge.RouterStatus?,
    )

    companion object {
        fun factory(configStore: RouterConfigStore): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return HomeViewModel(configStore = configStore) as T
                }
            }
    }
}
