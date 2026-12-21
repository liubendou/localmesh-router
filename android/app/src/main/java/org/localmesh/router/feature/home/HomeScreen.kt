package org.localmesh.router.feature.home

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.g00fy2.quickie.QRResult
import io.github.g00fy2.quickie.ScanQRCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.localmesh.router.IncomingSharePayload
import org.localmesh.router.core.PublicDownloadsExporter
import org.localmesh.router.core.ReceivedFileItem
import org.localmesh.router.data.RouterPrefsStore
import org.localmesh.router.feature.home.tabs.DashboardTab
import org.localmesh.router.feature.home.tabs.MeshTab
import org.localmesh.router.feature.home.tabs.NodePortalTab
import org.localmesh.router.feature.home.tabs.RelayTab
import org.localmesh.router.service.RouterMeshForegroundService
import org.localmesh.router.ui.components.InviteFriendDialog
import org.localmesh.router.ui.components.QrCodeDialog
import org.localmesh.router.ui.components.StatusPill
import org.localmesh.router.ui.theme.MeshPalette
import java.io.File
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    appName: String,
    incomingShareFlow: StateFlow<IncomingSharePayload?>? = null,
    onIncomingShareConsumed: () -> Unit = {},
    viewModel: HomeViewModel = viewModel(
        factory = HomeViewModel.factory(
            configStore = RouterPrefsStore(LocalContext.current.applicationContext),
        )
    ),
) {
    val context = LocalContext.current
    val uiScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val serviceRuntime by RouterMeshForegroundService.runtimeState.collectAsStateWithLifecycle()
    val incomingShare = incomingShareFlow?.collectAsStateWithLifecycle()?.value

    LaunchedEffect(incomingShare?.id) {
        val payload = incomingShare ?: return@LaunchedEffect
        try {
            val res = withContext(Dispatchers.IO) {
                PublicDownloadsExporter.saveSharedContentToAirdrop(
                    context = context,
                    uris = payload.uris,
                    sharedText = payload.text,
                )
            }
            val files = withContext(Dispatchers.IO) {
                PublicDownloadsExporter.exportAndListReceivedFiles(context)
            }
            viewModel.updateReceivedFiles(files)
            if (res.savedCount > 0) {
                viewModel.selectTab(MainTab.MESH)
                viewModel.showMessage("已空投到内网公共墙：${res.savedCount} 项（${res.firstFileName.orEmpty()}）")
            } else {
                viewModel.showMessage("空投失败：${res.error ?: "未读取到有效文件"}")
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            viewModel.showMessage("处理分享文件失败：${e.message ?: "未知错误"}")
        } finally {
            onIncomingShareConsumed()
        }
    }

    LaunchedEffect(serviceRuntime) {
        viewModel.applyServiceRuntimeState(serviceRuntime)
    }

    LaunchedEffect(Unit) {
        while (isActive) {
            viewModel.refreshSnapshot()
            val files = withContext(Dispatchers.IO) {
                PublicDownloadsExporter.exportAndListReceivedFiles(context)
            }
            viewModel.updateReceivedFiles(files)
            delay(3_000L)
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeSnackbar()
    }

    val qrScannerLauncher = rememberLauncherForActivityResult(ScanQRCode()) { result ->
        when (result) {
            is QRResult.QRSuccess -> {
                val raw = result.content.rawValue.orEmpty()
                if (raw.isNotBlank()) {
                    viewModel.handleQrScanResult(raw)
                } else {
                    viewModel.showMessage("扫描结果为空")
                }
            }
            is QRResult.QRMissingPermission -> viewModel.showMessage("需要相机权限才能扫码配对")
            is QRResult.QRError -> viewModel.showMessage("扫码异常：${result.exception.message ?: "未知错误"}")
            is QRResult.QRUserCanceled -> Unit
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        uiScope.launch {
            try {
                val outboxDir = File(context.cacheDir, "outbox_${System.currentTimeMillis()}").apply { mkdirs() }
                val copiedFiles = withContext(Dispatchers.IO) {
                    copyUrisToTempDir(context, uris, outboxDir)
                }
                viewModel.sendTempFilesToSelectedPeers(copiedFiles, outboxDir)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                viewModel.showMessage("读取所选文件失败：${e.message ?: "未知错误"}")
            }
        }
    }

    val copyToClipboard: (String, String) -> Unit = { label, text ->
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        clipboard?.setPrimaryClip(ClipData.newPlainText(label, text))
        viewModel.showMessage("已复制$label")
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MeshPalette.DeepBg,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = appName,
                        fontWeight = FontWeight.SemiBold,
                        color = MeshPalette.TextPrimary,
                    )
                },
                navigationIcon = {
                    Box(modifier = Modifier.padding(start = 12.dp)) {
                        StatusPill(
                            label = if (state.isServiceRunning) "在线" else "待机",
                            active = state.isServiceRunning,
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { viewModel.refreshSnapshot() }) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "刷新状态",
                            tint = MeshPalette.ElectricCyan,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MeshPalette.DeepBg,
                    titleContentColor = MeshPalette.TextPrimary,
                ),
            )
        },
        bottomBar = {
            NavigationBar(
                containerColor = MeshPalette.CardSurface,
                tonalElevation = 0.dp,
            ) {
                MainTab.entries.forEach { tab ->
                    val selected = state.selectedTab == tab
                    val icon = when (tab) {
                        MainTab.DASHBOARD -> Icons.Rounded.Dashboard
                        MainTab.NODE_PORTAL -> Icons.Rounded.VpnKey
                        MainTab.MESH -> Icons.Rounded.Hub
                        MainTab.RELAY -> Icons.Rounded.CellTower
                    }
                    NavigationBarItem(
                        selected = selected,
                        onClick = { viewModel.selectTab(tab) },
                        icon = {
                            Icon(
                                imageVector = icon,
                                contentDescription = tab.label,
                            )
                        },
                        label = {
                            Text(
                                text = tab.label,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = MeshPalette.DeepBg,
                            selectedTextColor = MeshPalette.ElectricCyan,
                            indicatorColor = MeshPalette.ElectricCyan,
                            unselectedIconColor = MeshPalette.TextMuted,
                            unselectedTextColor = MeshPalette.TextMuted,
                        ),
                    )
                }
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            when (state.selectedTab) {
                MainTab.DASHBOARD -> DashboardTab(
                    state = state,
                    onToggleService = {
                        if (state.isServiceRunning) {
                            RouterMeshForegroundService.stopAll(context)
                            viewModel.showMessage("正在停止 LocalMesh 与软路由服务…")
                        } else {
                            RouterMeshForegroundService.startAll(context)
                            viewModel.showMessage("正在启动一体化引擎…")
                        }
                    },
                    onSelectRoutingMode = { mode ->
                        viewModel.setRoutingMode(mode) {
                            if (state.isServiceRunning) {
                                RouterMeshForegroundService.reloadRouter(context)
                            }
                        }
                    },
                    onOpenLocalMeshVerse = {
                        openLocalUrl(context, "http://127.0.0.1:${state.settings.webPort}/") {
                            viewModel.showMessage(it)
                        }
                    },
                    onOpenInviteDialog = viewModel::openInviteDialog,
                    onTestNode = { viewModel.testCurrentNode() },
                    onCopy = copyToClipboard,
                    onShowQr = { title, subtitle, payload ->
                        viewModel.showQrModal(title, subtitle, payload)
                    },
                    onOpenHotspotSettings = { openHotspotSettings(context) { viewModel.showMessage(it) } },
                    onOpenBatterySettings = { openBatterySettings(context) { viewModel.showMessage(it) } },
                )

                MainTab.NODE_PORTAL -> NodePortalTab(
                    state = state,
                    onSubscriptionUrlChange = viewModel::updateSubscriptionUrl,
                    onFetchSubscription = viewModel::fetchSubscription,
                    onSelectSubscriptionNode = { node ->
                        viewModel.selectSubscriptionNode(node) {
                            if (state.isServiceRunning) {
                                RouterMeshForegroundService.reloadRouter(context)
                            }
                        }
                    },
                    onRawImportChange = viewModel::updateRawImport,
                    onParseImport = viewModel::parseAndFillNode,
                    onEditorChange = viewModel::updateNodeEditor,
                    onSaveAndReload = {
                        viewModel.saveNodeConfig {
                            if (state.isServiceRunning) {
                                RouterMeshForegroundService.reloadRouter(context)
                                viewModel.showMessage("节点已保存，正在热重载软路由…")
                            }
                        }
                    },
                    onSelectRoutingMode = { mode ->
                        viewModel.setRoutingMode(mode) {
                            if (state.isServiceRunning) {
                                RouterMeshForegroundService.reloadRouter(context)
                            }
                        }
                    },
                    onToggleBlockAds = { enabled ->
                        viewModel.setBlockAds(enabled) {
                            if (state.isServiceRunning) {
                                RouterMeshForegroundService.reloadRouter(context)
                            }
                        }
                    },
                    onCustomRulesChange = viewModel::updateCustomRulesInput,
                    onToggleCustomRulesExpanded = viewModel::toggleCustomRulesExpanded,
                    onSaveCustomRules = {
                        viewModel.saveCustomRules {
                            if (state.isServiceRunning) {
                                RouterMeshForegroundService.reloadRouter(context)
                                viewModel.showMessage("规则已保存，正在热重载软路由…")
                            }
                        }
                    },
                    onPortalUrlChange = viewModel::updatePortalUrl,
                    onToggleKeepAlive = { enabled ->
                        viewModel.setPortalKeepAliveEnabled(enabled) {
                            if (state.isServiceRunning) {
                                RouterMeshForegroundService.refreshKeepAlive(context)
                            }
                        }
                    },
                    onProbePortalNow = viewModel::probePortalNow,
                )

                MainTab.MESH -> MeshTab(
                    state = state,
                    onRotatePairingCode = viewModel::rotatePairingCode,
                    onShowPairingQr = { payload ->
                        viewModel.showQrModal(
                            title = "LocalMesh 配对二维码",
                            subtitle = "另一台设备打开本应用扫码即可秒连信任圈",
                            payload = payload,
                        )
                    },
                    onScanQr = { qrScannerLauncher.launch(null) },
                    onManualAddrChange = viewModel::updateManualPairAddr,
                    onManualCodeChange = viewModel::updateManualPairCode,
                    onManualPair = { viewModel.pairWith() },
                    onTogglePeer = viewModel::togglePeerSelection,
                    onPickAndSendFiles = { filePickerLauncher.launch(arrayOf("*/*")) },
                    onOpenReceivedFile = { item ->
                        openPublicMediaUri(context, item) { viewModel.showMessage(it) }
                    },
                    onShareReceivedFile = { item ->
                        sharePublicMediaUri(context, item) { viewModel.showMessage(it) }
                    },
                    onCopy = copyToClipboard,
                    onShowQr = { title, subtitle, payload ->
                        viewModel.showQrModal(title, subtitle, payload)
                    },
                )

                MainTab.RELAY -> RelayTab(
                    state = state,
                    onCopy = copyToClipboard,
                    onOpenHotspotSettings = { openHotspotSettings(context) { viewModel.showMessage(it) } },
                )
            }
        }
    }

    state.qrModal?.let { modal ->
        QrCodeDialog(
            title = modal.title,
            subtitle = modal.subtitle,
            payload = modal.payload,
            onCopy = { copyToClipboard(modal.title, modal.payload) },
            onDismiss = viewModel::dismissQrModal,
        )
    }

    if (state.showInviteDialog) {
        InviteFriendDialog(
            clientIp = state.network.preferredClientIp,
            webPort = state.settings.webPort,
            ssidInput = state.hotspotSsidInput,
            passInput = state.hotspotPassInput,
            savedSsid = state.settings.hotspotSsid,
            savedPass = state.settings.hotspotPass,
            onSsidChange = viewModel::updateHotspotSsidInput,
            onPassChange = viewModel::updateHotspotPassInput,
            onSaveHotspot = viewModel::saveHotspotCredentials,
            onCopy = copyToClipboard,
            onDismiss = viewModel::dismissInviteDialog,
        )
    }
}

private fun openLocalUrl(context: Context, url: String, onError: (String) -> Unit) {
    try {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (_: Exception) {
        onError("未找到可用的浏览器，请手动访问 $url")
    }
}

private fun openPublicMediaUri(context: Context, item: ReceivedFileItem, onError: (String) -> Unit) {
    val uriStr = item.publicUri ?: run {
        onError("文件尚未导出至公开下载目录")
        return
    }
    try {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(Uri.parse(uriStr), item.mimeType.ifBlank { "*/*" })
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    } catch (_: Exception) {
        onError("没有找到可打开 ${item.name} 的应用")
    }
}

private fun sharePublicMediaUri(context: Context, item: ReceivedFileItem, onError: (String) -> Unit) {
    val uriStr = item.publicUri ?: run {
        onError("文件尚未导出至公开下载目录")
        return
    }
    try {
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = item.mimeType.ifBlank { "*/*" }
            putExtra(Intent.EXTRA_STREAM, Uri.parse(uriStr))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(intent, "分享 ${item.name}").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    } catch (_: Exception) {
        onError("拉起系统分享失败：${item.name}")
    }
}

private fun openHotspotSettings(context: Context, onError: (String) -> Unit) {
    val candidates = listOf(
        Intent().setClassName("com.android.settings", "com.android.settings.TetherSettings"),
        Intent(Settings.ACTION_WIRELESS_SETTINGS),
        Intent(Settings.ACTION_SETTINGS),
    )
    for (intent in candidates) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return
        } catch (_: Exception) {
            // Try next fallback intent
        }
    }
    onError("无法打开系统热点设置，请手动前往设置 → 个人热点")
}

private fun openBatterySettings(context: Context, onError: (String) -> Unit) {
    val candidates = listOf(
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.fromParts("package", context.packageName, null)
        },
        Intent(Settings.ACTION_SETTINGS),
    )
    for (intent in candidates) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
            return
        } catch (_: Exception) {
            // Try next fallback intent
        }
    }
    onError("无法打开电池优化设置，请手动前往设置 → 电池")
}

private fun copyUrisToTempDir(context: Context, uris: List<Uri>, outboxDir: File): List<File> {
    val results = ArrayList<File>(uris.size)
    val resolver = context.contentResolver
    for ((idx, uri) in uris.withIndex()) {
        val rawName = resolveDisplayName(context, uri) ?: "file_${idx + 1}"
        val safeBaseName = File(rawName).name
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .take(120)
            .ifBlank { "file_${UUID.randomUUID().toString().take(8)}" }
        var target = File(outboxDir, safeBaseName)
        if (target.exists()) {
            target = File(outboxDir, "${idx + 1}_$safeBaseName")
        }
        resolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output ->
                input.copyTo(output)
            }
            results.add(target)
        }
    }
    return results
}

private fun resolveDisplayName(context: Context, uri: Uri): String? {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) return cursor.getString(idx)
                    }
                }
        }
    } else {
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (idx >= 0) return cursor.getString(idx)
                    }
                }
        }
    }
    return uri.lastPathSegment
}
