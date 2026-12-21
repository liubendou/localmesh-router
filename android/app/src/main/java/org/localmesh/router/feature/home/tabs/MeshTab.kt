package org.localmesh.router.feature.home.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.localmesh.router.bridge.MeshPeer
import org.localmesh.router.core.Formatters
import org.localmesh.router.core.NicRole
import org.localmesh.router.core.ReceivedFileItem
import org.localmesh.router.feature.home.HomeUiState
import org.localmesh.router.ui.components.EndpointRow
import org.localmesh.router.ui.components.SectionCard
import org.localmesh.router.ui.components.StatusPill
import org.localmesh.router.ui.theme.MeshPalette

@Composable
fun MeshTab(
    state: HomeUiState,
    onRotatePairingCode: () -> Unit,
    onShowPairingQr: (payload: String) -> Unit,
    onScanQr: () -> Unit,
    onManualAddrChange: (String) -> Unit,
    onManualCodeChange: (String) -> Unit,
    onManualPair: () -> Unit,
    onTogglePeer: (String) -> Unit,
    onPickAndSendFiles: () -> Unit,
    onOpenReceivedFile: (ReceivedFileItem) -> Unit,
    onShareReceivedFile: (ReceivedFileItem) -> Unit,
    onCopy: (label: String, text: String) -> Unit,
    onShowQr: (title: String, subtitle: String, payload: String) -> Unit,
) {
    // Always prefer hotspot AP / USB tether over upstream campus Wi-Fi (wlan0).
    val bestIp = state.network.preferredClientIp
    val hotspotNic = state.network.interfaces.firstOrNull { it.role == NicRole.HOTSPOT_AP }
    val pairingCode = state.meshInfo.pairingCode.ifBlank { "------" }
    val webUiUrl = "http://$bestIp:${state.settings.webPort}"
    val onlineClients = state.routerStatus.connectedClients

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Hotspot indicator banner
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = if (hotspotNic != null) MeshPalette.EmeraldDim.copy(alpha = 0.65f) else MeshPalette.AmberDim,
                border = BorderStroke(
                    1.dp,
                    if (hotspotNic != null) MeshPalette.Emerald.copy(alpha = 0.65f) else MeshPalette.Amber.copy(alpha = 0.6f),
                ),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = if (hotspotNic != null) {
                        "热点就绪：${hotspotNic.ipv4} (${hotspotNic.name}) · 另一台手机直连此地址"
                    } else {
                        "未检测到手机热点：请先在总控台打开个人热点，否则其他手机无法直连"
                    },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (hotspotNic != null) MeshPalette.Emerald else MeshPalette.Amber,
                )
            }
        }

        // Live online LAN clients (WebSocket + Proxy)
        item {
            SectionCard(
                title = "实时在线内网终端",
                subtitle = "网页在线 ${state.routerStatus.verseOnlineCount} 台 · 活跃/近期代理终端 ${onlineClients.count { it.source != "web" }} 台",
                icon = Icons.Rounded.Devices,
                iconTint = MeshPalette.ElectricCyan,
                trailing = {
                    StatusPill(
                        label = "${onlineClients.size} 条会话",
                        active = onlineClients.isNotEmpty() || state.routerStatus.verseOnlineCount > 0,
                    )
                },
            ) {
                if (onlineClients.isEmpty()) {
                    Text(
                        text = "暂无网页或代理客户端连接记录（支持访问 $webUiUrl 或扫码连接）。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MeshPalette.TextMuted,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        onlineClients.take(12).forEach { client ->
                            val badge = if (client.source == "web") "网页 MeshVerse" else "代理 :${state.settings.proxyPort}"
                            val badgeColor = if (client.source == "web") MeshPalette.Emerald else MeshPalette.ElectricCyan
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MeshPalette.CardElevated)
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (client.label.isNotBlank()) "${client.label} (${client.ip})" else client.ip,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MeshPalette.TextPrimary,
                                )
                                Text(
                                    text = badge,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = badgeColor,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Received files exported to public Downloads/LocalMesh
        item {
            SectionCard(
                title = "已收文件（公开下载 / LocalMesh）",
                subtitle = "自动通过 MediaStore 导出，零存储权限即可打开或分享",
                icon = Icons.Rounded.FolderOpen,
                iconTint = MeshPalette.Emerald,
            ) {
                if (state.receivedFiles.isEmpty()) {
                    Text(
                        text = "暂未收到文件。你也可以在相册/微信/文件管理点「分享 → LocalMesh Router」一键投放到内网公共墙。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MeshPalette.TextMuted,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.receivedFiles.take(15).forEach { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MeshPalette.CardElevated)
                                    .padding(start = 10.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.name,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        color = MeshPalette.TextPrimary,
                                        maxLines = 1,
                                    )
                                    Text(
                                        text = "${item.sourceTag} · ${Formatters.formatBytes(item.sizeBytes)}${if (item.publicUri != null) " · 已导出下载目录" else ""}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MeshPalette.TextSecondary,
                                    )
                                }
                                IconButton(
                                    onClick = { onOpenReceivedFile(item) },
                                    enabled = item.publicUri != null,
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                        contentDescription = "打开 ${item.name}",
                                        tint = if (item.publicUri != null) MeshPalette.ElectricCyan else MeshPalette.TextMuted,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                IconButton(
                                    onClick = { onShareReceivedFile(item) },
                                    enabled = item.publicUri != null,
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Share,
                                        contentDescription = "分享 ${item.name}",
                                        tint = if (item.publicUri != null) MeshPalette.Emerald else MeshPalette.TextMuted,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        // Pairing code card
        item {
            SectionCard(
                title = "本机 6 位配对码",
                subtitle = if (state.meshInfo.running) "ID: ${state.meshInfo.shortId.ifBlank { "已启动" }} · 剩余 ${state.meshInfo.pairingTtlSecs}s" else "请先在总控台启动 LocalMesh 引擎",
                icon = Icons.Rounded.QrCode2,
                trailing = {
                    StatusPill(
                        label = if (state.meshInfo.running) "组网在线" else "离线",
                        active = state.meshInfo.running,
                    )
                },
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MeshPalette.CardElevated,
                    border = BorderStroke(1.dp, MeshPalette.ElectricCyan.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = pairingCode,
                            style = MaterialTheme.typography.headlineMedium,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = MeshPalette.ElectricCyan,
                            letterSpacing = androidx.compose.ui.unit.TextUnit(4f, androidx.compose.ui.unit.TextUnitType.Sp),
                        )
                        Row {
                            IconButton(onClick = onRotatePairingCode) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "刷新配对码",
                                    tint = MeshPalette.TextPrimary,
                                )
                            }
                            IconButton(
                                onClick = {
                                    val payload = Formatters.buildPairingQrPayload(
                                        ip = bestIp,
                                        quicPort = state.settings.quicPort,
                                        code = pairingCode,
                                    )
                                    onShowPairingQr(payload)
                                },
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.QrCode2,
                                    contentDescription = "显示配对二维码",
                                    tint = MeshPalette.ElectricCyan,
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onScanQr,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MeshPalette.ElectricCyan,
                            contentColor = MeshPalette.DeepBg,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QrCodeScanner,
                            contentDescription = "扫码配对",
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("扫码配对", fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = onRotatePairingCode,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MeshPalette.BorderSubtle),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "刷新配对码",
                            tint = MeshPalette.TextPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("刷新配对码", color = MeshPalette.TextPrimary)
                    }
                }

                EndpointRow(
                    label = "内嵌 WebUI（免装 App 收发）",
                    value = webUiUrl,
                    badgeColor = MeshPalette.Emerald,
                    onCopy = { onCopy("WebUI 地址", webUiUrl) },
                    onShowQr = { onShowQr("LocalMesh WebUI", "浏览器打开即可收发文件", webUiUrl) },
                )
            }
        }

        // Manual pairing
        item {
            SectionCard(
                title = "手动配对设备",
                subtitle = "输入对端 IP:端口 与 6 位配对码加入信任圈",
                icon = Icons.Rounded.Link,
                iconTint = MeshPalette.Amber,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = state.manualPairAddr,
                        onValueChange = onManualAddrChange,
                        modifier = Modifier.weight(2f),
                        label = { Text("IP:端口") },
                        placeholder = { Text("192.168.43.20:7777") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                    )
                    OutlinedTextField(
                        value = state.manualPairCode,
                        onValueChange = { onManualCodeChange(it.filter(Char::isDigit).take(6)) },
                        modifier = Modifier.weight(1f),
                        label = { Text("配对码") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                    )
                }
                OutlinedButton(
                    onClick = onManualPair,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, MeshPalette.Amber.copy(alpha = 0.6f)),
                ) {
                    Text("发起配对握手", color = MeshPalette.Amber, fontWeight = FontWeight.Medium)
                }
            }
        }

        // Discovered + Trusted peers & send files
        item {
            val selectedCount = state.selectedPeerAddrs.size
            val sendBtnText = when (selectedCount) {
                0 -> "勾选设备后发送文件"
                1 -> "QUIC 多流直传文件（1 台）"
                else -> "1 对 $selectedCount P2P 接力广播文件"
            }

            SectionCard(
                title = "局域网节点与信任圈",
                subtitle = "信任 ${state.trustedPeers.size} 台 · 发现 ${state.discoveredPeers.size} 台",
                icon = Icons.Rounded.Devices,
                iconTint = MeshPalette.Emerald,
            ) {
                if (state.trustedPeers.isEmpty() && state.discoveredPeers.isEmpty()) {
                    Text(
                        text = "暂未发现局域网节点，确保双方处于同一热点/局域网且 LocalMesh 已启动。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MeshPalette.TextMuted,
                    )
                } else {
                    if (state.trustedPeers.isNotEmpty()) {
                        Text(
                            text = "信任圈设备（勾选发送目标）",
                            style = MaterialTheme.typography.labelMedium,
                            color = MeshPalette.Emerald,
                        )
                        state.trustedPeers.forEach { peer ->
                            PeerRow(
                                peer = peer,
                                selected = state.selectedPeerAddrs.contains(peer.addr),
                                onToggle = { onTogglePeer(peer.addr) },
                                onQuickPair = null,
                            )
                        }
                    }
                    if (state.discoveredPeers.isNotEmpty()) {
                        Text(
                            text = "局域网自动发现",
                            style = MaterialTheme.typography.labelMedium,
                            color = MeshPalette.ElectricCyan,
                        )
                        state.discoveredPeers.forEach { peer ->
                            PeerRow(
                                peer = peer,
                                selected = state.selectedPeerAddrs.contains(peer.addr),
                                onToggle = { onTogglePeer(peer.addr) },
                                onQuickPair = { onManualAddrChange(peer.addr) },
                            )
                        }
                    }
                }

                Button(
                    onClick = onPickAndSendFiles,
                    enabled = selectedCount > 0 && !state.isSendingFiles,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MeshPalette.Emerald,
                        contentColor = MeshPalette.DeepBg,
                    ),
                ) {
                    if (state.isSendingFiles) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MeshPalette.DeepBg,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.UploadFile,
                            contentDescription = "选择并发送文件",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(sendBtnText, fontWeight = FontWeight.SemiBold)
                }
            }
        }

        // Recent transfer events
        item {
            SectionCard(
                title = "最近传输与组网记录",
                icon = Icons.Rounded.History,
                iconTint = MeshPalette.TextSecondary,
            ) {
                if (state.meshEvents.isEmpty()) {
                    Text(
                        text = "暂无传输记录。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MeshPalette.TextMuted,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.meshEvents.takeLast(20).asReversed().forEach { ev ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MeshPalette.CardElevated)
                                    .padding(10.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Text(
                                        text = ev.title,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.Medium,
                                        color = MeshPalette.TextPrimary,
                                    )
                                    if (ev.timestamp.isNotBlank()) {
                                        Text(
                                            text = ev.timestamp,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MeshPalette.TextMuted,
                                        )
                                    }
                                }
                                if (ev.detail.isNotBlank()) {
                                    Text(
                                        text = ev.detail,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = MeshPalette.TextSecondary,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PeerRow(
    peer: MeshPeer,
    selected: Boolean,
    onToggle: () -> Unit,
    onQuickPair: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (selected) MeshPalette.CyanDim.copy(alpha = 0.45f) else MeshPalette.CardElevated)
            .clickable(onClick = onToggle)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = selected,
            onCheckedChange = { onToggle() },
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = peer.name,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = MeshPalette.TextPrimary,
            )
            Text(
                text = "${peer.addr.ifBlank { peer.deviceId.take(12) }}${if (peer.platform.isNotBlank()) " · ${peer.platform}" else ""}",
                style = MaterialTheme.typography.labelSmall,
                fontFamily = FontFamily.Monospace,
                color = MeshPalette.TextSecondary,
            )
        }
        if (onQuickPair != null && !peer.trusted) {
            OutlinedButton(
                onClick = onQuickPair,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, MeshPalette.Amber.copy(alpha = 0.5f)),
            ) {
                Text("填入配对", style = MaterialTheme.typography.labelSmall, color = MeshPalette.Amber)
            }
        }
    }
}
