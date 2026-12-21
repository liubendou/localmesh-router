package org.localmesh.router.feature.home

import androidx.compose.runtime.Immutable
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import org.localmesh.router.bridge.MeshEventItem
import org.localmesh.router.bridge.MeshInfo
import org.localmesh.router.bridge.MeshPeer
import org.localmesh.router.bridge.NodeTestResult
import org.localmesh.router.bridge.PortalProbeResult
import org.localmesh.router.bridge.RouterStatus
import org.localmesh.router.core.NetworkSnapshot
import org.localmesh.router.core.ReceivedFileItem
import org.localmesh.router.data.SavedAppSettings

enum class MainTab(val label: String) {
    DASHBOARD("总控台"),
    NODE_PORTAL("节点保活"),
    MESH("内网组网"),
    RELAY("中继扩展"),
}

@Immutable
data class QrModalData(
    val title: String,
    val subtitle: String,
    val payload: String,
)

@Immutable
data class NodeEditorState(
    val rawImportInput: String = "",
    val server: String = "",
    val port: String = "443",
    val uuid: String = "",
    val sni: String = "",
    val pubkey: String = "",
    val shortId: String = "",
    val xhttpHost: String = "",
    val xhttpPath: String = "/",
    val remark: String = "",
)

@Immutable
data class HomeUiState(
    val selectedTab: MainTab = MainTab.DASHBOARD,
    val isNativeAvailable: Boolean = false,
    val nativeLoadError: String? = null,
    val isServiceRunning: Boolean = false,
    val isBusy: Boolean = false,
    val isTestingNode: Boolean = false,
    val isProbingPortal: Boolean = false,
    val isSendingFiles: Boolean = false,
    val settings: SavedAppSettings = SavedAppSettings(),
    val network: NetworkSnapshot = NetworkSnapshot(),
    val meshInfo: MeshInfo = MeshInfo(),
    val routerStatus: RouterStatus = RouterStatus(),
    val discoveredPeers: ImmutableList<MeshPeer> = persistentListOf(),
    val trustedPeers: ImmutableList<MeshPeer> = persistentListOf(),
    val meshEvents: ImmutableList<MeshEventItem> = persistentListOf(),
    val receivedFiles: ImmutableList<ReceivedFileItem> = persistentListOf(),
    val selectedPeerAddrs: ImmutableList<String> = persistentListOf(),
    val nodeEditor: NodeEditorState = NodeEditorState(),
    val subscriptionUrlInput: String = "",
    val isFetchingSubscription: Boolean = false,
    val subscriptionSummary: String = "",
    val subscriptionNodes: ImmutableList<org.localmesh.router.core.RouterNodeConfig> = persistentListOf(),
    val portalUrlInput: String = SavedAppSettings.DEFAULT_PORTAL_PROBE_URL,
    val customRulesInput: String = "",
    val customRulesExpanded: Boolean = false,
    val manualPairAddr: String = "",
    val manualPairCode: String = "",
    val lastNodeTest: NodeTestResult? = null,
    val lastPortalProbe: PortalProbeResult? = null,
    val lastPortalProbeTimeMs: Long = 0L,
    val keepAliveActive: Boolean = false,
    val qrModal: QrModalData? = null,
    val showInviteDialog: Boolean = false,
    val hotspotSsidInput: String = "",
    val hotspotPassInput: String = "",
    val snackbarMessage: String? = null,
    val lastError: String? = null,
)
