package org.localmesh.router.feature.home.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.OpenInBrowser
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Router
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.localmesh.router.core.Formatters
import org.localmesh.router.core.NicRole
import org.localmesh.router.core.RoutingMode
import org.localmesh.router.feature.home.HomeUiState
import org.localmesh.router.ui.components.EndpointRow
import org.localmesh.router.ui.components.RoutingModeSelector
import org.localmesh.router.ui.components.SectionCard
import org.localmesh.router.ui.components.StatusPill
import org.localmesh.router.ui.theme.MeshPalette

@Composable
fun DashboardTab(
    state: HomeUiState,
    onToggleService: () -> Unit,
    onSelectRoutingMode: (RoutingMode) -> Unit,
    onOpenLocalMeshVerse: () -> Unit,
    onOpenInviteDialog: () -> Unit,
    onTestNode: () -> Unit,
    onCopy: (label: String, text: String) -> Unit,
    onShowQr: (title: String, subtitle: String, payload: String) -> Unit,
    onOpenHotspotSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
) {
    val clientIp = state.network.preferredClientIp
    val hotspotNic = state.network.interfaces.firstOrNull { it.role == NicRole.HOTSPOT_AP }
    val proxyAddr = "$clientIp:${state.settings.proxyPort}"
    val pacUrl = "http://$clientIp:${state.settings.pacPort}/proxy.pac"
    val webUiUrl = "http://$clientIp:${state.settings.webPort}"
    val shortMeshUrl = "http://mesh.local:${state.settings.webPort}"
    val voiceHttpsUrl = "https://$clientIp:7443/"
    val tgSocksUrl = "tg://socks?server=$clientIp&port=${state.settings.proxyPort}"
    val uniqueClientIps = state.routerStatus.connectedClients.map { it.ip }.filter { it.isNotBlank() }.toSet()
    val onlineDeviceCount = maxOf(state.routerStatus.verseOnlineCount, uniqueClientIps.size) + state.trustedPeers.size

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Hotspot status banner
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
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (hotspotNic != null) {
                            "热点就绪：${hotspotNic.ipv4} (${hotspotNic.name})"
                        } else {
                            "未检测到手机热点：请先点下方「打开热点设置」开启，否则另一台手机无法直连内网"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (hotspotNic != null) MeshPalette.Emerald else MeshPalette.Amber,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        if (!state.isNativeAvailable) {
            item {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MeshPalette.AmberDim,
                    border = BorderStroke(1.dp, MeshPalette.Amber.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = "提示：${state.nativeLoadError ?: "当前未挂载 libmesh_router.so，界面已进入预览降级模式"}",
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MeshPalette.Amber,
                    )
                }
            }
        }

        // Master engine control card
        item {
            SectionCard(
                title = "一体化核心引擎",
                subtitle = if (state.isServiceRunning) "前台常驻保活中 · WifiLock + WakeLock 已挂载" else "已就绪，点击一键启动软路由与内网组网",
                icon = Icons.Rounded.Router,
                iconTint = if (state.isServiceRunning) MeshPalette.Emerald else MeshPalette.ElectricCyan,
                trailing = {
                    StatusPill(
                        label = if (state.isServiceRunning) "运行中" else "已停止",
                        active = state.isServiceRunning,
                    )
                },
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MiniStatusBox(
                            modifier = Modifier.weight(1f),
                            label = "代理 :${state.settings.proxyPort}",
                            active = state.routerStatus.proxyRunning,
                        )
                        MiniStatusBox(
                            modifier = Modifier.weight(1f),
                            label = "PAC :${state.settings.pacPort}",
                            active = state.routerStatus.pacRunning,
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        MiniStatusBox(
                            modifier = Modifier.weight(1f),
                            label = "QUIC :${state.settings.quicPort}",
                            active = state.meshInfo.running,
                        )
                        MiniStatusBox(
                            modifier = Modifier.weight(1f),
                            label = "Web :${state.settings.webPort}",
                            active = state.meshInfo.running,
                        )
                    }
                }

                if (state.isServiceRunning || state.routerStatus.totalConnections > 0L) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "活跃连接 ${state.routerStatus.activeConnections} / 累计 ${state.routerStatus.totalConnections}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MeshPalette.TextSecondary,
                        )
                        Text(
                            text = "↑ ${Formatters.formatBytes(state.routerStatus.bytesUp)}  ↓ ${Formatters.formatBytes(state.routerStatus.bytesDown)}",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MeshPalette.ElectricCyan,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onToggleService,
                        enabled = !state.isBusy,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = if (state.isServiceRunning) MeshPalette.CoralError else MeshPalette.ElectricCyan,
                            contentColor = if (state.isServiceRunning) MeshPalette.TextPrimary else MeshPalette.DeepBg,
                        ),
                    ) {
                        if (state.isBusy) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MeshPalette.DeepBg,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.PowerSettingsNew,
                                contentDescription = if (state.isServiceRunning) "停止全部服务" else "启动全部服务",
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = if (state.isServiceRunning) "停止全部服务" else "一键启动全套",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    OutlinedButton(
                        onClick = onTestNode,
                        enabled = !state.isTestingNode,
                        modifier = Modifier.height(48.dp),
                        shape = RoundedCornerShape(14.dp),
                        border = BorderStroke(1.dp, MeshPalette.ElectricCyan.copy(alpha = 0.6f)),
                    ) {
                        if (state.isTestingNode) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MeshPalette.ElectricCyan,
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.Speed,
                                contentDescription = "测试节点延迟",
                                tint = MeshPalette.ElectricCyan,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = "测延迟", color = MeshPalette.ElectricCyan)
                    }
                }

                state.lastNodeTest?.let { test ->
                    Text(
                        text = "最近测速：HTTP ${test.statusCode} · ${test.latencyMs} ms ${if (test.detail.isNotBlank()) "· ${test.detail}" else ""}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (test.statusCode in 200..399) MeshPalette.Emerald else MeshPalette.Amber,
                    )
                }

                state.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                    Text(
                        text = "最近错误：$err",
                        style = MaterialTheme.typography.bodySmall,
                        color = MeshPalette.CoralError,
                    )
                }

                RoutingModeSelector(
                    selected = state.settings.routingMode,
                    onSelect = onSelectRoutingMode,
                )
                Text(
                    text = state.settings.routingMode.summary,
                    style = MaterialTheme.typography.labelSmall,
                    color = MeshPalette.TextSecondary,
                )
            }
        }

        // MeshVerse quick-join card
        item {
            SectionCard(
                title = "离线迷你互联网 · 极速拉人入网",
                subtitle = "免配对聊天室 / 公共空投墙 / 同步画板 / 局域网语音对讲",
                icon = Icons.Rounded.Bolt,
                iconTint = MeshPalette.Emerald,
                trailing = {
                    StatusPill(
                        label = if (state.meshInfo.running) "可访问" else "待启动",
                        active = state.meshInfo.running,
                    )
                },
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onOpenLocalMeshVerse,
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MeshPalette.Emerald,
                            contentColor = MeshPalette.DeepBg,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.OpenInBrowser,
                            contentDescription = "本机打开迷你互联网",
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "本机打开",
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }

                    Button(
                        onClick = onOpenInviteDialog,
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MeshPalette.CyanDim,
                            contentColor = MeshPalette.ElectricCyan,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QrCode2,
                            contentDescription = "扫码拉朋友入网",
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "拉朋友入网",
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                EndpointRow(
                    label = "免记 IP 短域名",
                    value = shortMeshUrl,
                    badgeColor = MeshPalette.Emerald,
                    onCopy = { onCopy("短域名入口", shortMeshUrl) },
                )
                EndpointRow(
                    label = "HTTPS 语音对讲入口",
                    value = voiceHttpsUrl,
                    badgeColor = MeshPalette.Amber,
                    onCopy = { onCopy("HTTPS 语音入口", voiceHttpsUrl) },
                )

                // Live connected clients strip
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MeshPalette.CardElevated,
                    border = BorderStroke(1.dp, MeshPalette.BorderSubtle.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "实时在线内网终端",
                                style = MaterialTheme.typography.labelMedium,
                                color = MeshPalette.ElectricCyan,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = "$onlineDeviceCount 台 · 网页在线 ${state.routerStatus.verseOnlineCount}",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = if (onlineDeviceCount > 0) MeshPalette.Emerald else MeshPalette.TextMuted,
                            )
                        }
                        if (state.routerStatus.connectedClients.isEmpty()) {
                            Text(
                                text = "暂无下游设备接入（朋友打开网页或连代理后自动显示 IP）",
                                style = MaterialTheme.typography.labelSmall,
                                color = MeshPalette.TextMuted,
                            )
                        } else {
                            state.routerStatus.connectedClients.take(8).forEach { client ->
                                val tag = if (client.source == "web") "网页" else "代理"
                                val extra = if (client.label.isNotBlank()) " · ${client.label}" else ""
                                Text(
                                    text = "[$tag] ${client.ip}$extra",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MeshPalette.TextPrimary,
                                )
                            }
                        }
                    }
                }
            }
        }

        // Proxy & PAC shareable endpoints
        item {
            SectionCard(
                title = "下游设备接入地址",
                subtitle = "优先使用热点 AP 地址，其次 USB-C 或上游 Wi-Fi",
                icon = Icons.Rounded.Hub,
            ) {
                EndpointRow(
                    label = "Telegram 一键直连代理（扫码直接拉起 TG）",
                    value = tgSocksUrl,
                    badgeColor = MeshPalette.Emerald,
                    onCopy = { onCopy("TG 直连链接", tgSocksUrl) },
                    onShowQr = {
                        onShowQr(
                            "Telegram 一键直连代理",
                            "另一台手机扫码或点击链接即可弹出 TG 内置代理连接按钮，零手输 IP/端口",
                            tgSocksUrl,
                        )
                    },
                )
                EndpointRow(
                    label = "混合代理（推荐 socks5h:// 防 DNS 泄露）",
                    value = "socks5h://$proxyAddr",
                    badgeColor = MeshPalette.ElectricCyan,
                    onCopy = { onCopy("SOCKS5h 代理地址", "socks5h://$proxyAddr") },
                    onShowQr = {
                        onShowQr(
                            "混合代理地址",
                            "CLI 请优先使用 socks5h:// 避免本地 DNS 污染；HTTP 代理可填 http://$proxyAddr",
                            "socks5h://$proxyAddr",
                        )
                    },
                )
                EndpointRow(
                    label = "动态自动分流 PAC",
                    value = pacUrl,
                    badgeColor = MeshPalette.Emerald,
                    onCopy = { onCopy("PAC 地址", pacUrl) },
                    onShowQr = {
                        onShowQr(
                            "PAC 自动代理脚本",
                            "局域网流量直连，外网走本机 REALITY 代理",
                            pacUrl,
                        )
                    },
                )
                EndpointRow(
                    label = "LocalMesh 内嵌 WebUI",
                    value = webUiUrl,
                    badgeColor = MeshPalette.Amber,
                    onCopy = { onCopy("WebUI 地址", webUiUrl) },
                    onShowQr = {
                        onShowQr(
                            "LocalMesh WebUI",
                            "同局域网设备扫码或浏览器直连收发文件",
                            webUiUrl,
                        )
                    },
                )
            }
        }

        // Active NIC interfaces
        item {
            SectionCard(
                title = "本机多网卡 IP",
                subtitle = "区分上游 Wi-Fi、手机热点 AP 与 USB-C 有线共享",
                icon = Icons.Rounded.Lan,
                iconTint = MeshPalette.Emerald,
            ) {
                if (state.network.interfaces.isEmpty()) {
                    Text(
                        text = "未检测到活跃局域网接口，请连接 Wi-Fi 或开启个人热点",
                        style = MaterialTheme.typography.bodySmall,
                        color = MeshPalette.TextSecondary,
                    )
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.network.interfaces.forEach { nic ->
                            val badgeColor = when (nic.role) {
                                NicRole.HOTSPOT_AP -> MeshPalette.Emerald
                                NicRole.USB_TETHER -> MeshPalette.Amber
                                NicRole.UPSTREAM_WIFI -> MeshPalette.ElectricCyan
                                NicRole.OTHER_LAN -> MeshPalette.TextSecondary
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MeshPalette.CardElevated)
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column {
                                    Text(
                                        text = nic.role.label,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = badgeColor,
                                        fontWeight = FontWeight.Medium,
                                    )
                                    Text(
                                        text = "接口：${nic.name}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MeshPalette.TextMuted,
                                    )
                                }
                                Text(
                                    text = nic.ipv4,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontFamily = FontFamily.Monospace,
                                    color = MeshPalette.TextPrimary,
                                )
                            }
                        }
                    }
                }
            }
        }

        // System shortcuts
        item {
            SectionCard(
                title = "系统直达快捷键",
                subtitle = "建议开启 5G Wi-Fi 共享热点并加入电池白名单",
                icon = Icons.Rounded.WifiTethering,
                iconTint = MeshPalette.Amber,
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onOpenHotspotSettings,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MeshPalette.BorderSubtle),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WifiTethering,
                            contentDescription = "打开热点设置",
                            tint = MeshPalette.ElectricCyan,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("打开热点设置", color = MeshPalette.TextPrimary)
                    }

                    OutlinedButton(
                        onClick = onOpenBatterySettings,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MeshPalette.BorderSubtle),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.BatterySaver,
                            contentDescription = "防杀后台设置",
                            tint = MeshPalette.Emerald,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("防杀后台设置", color = MeshPalette.TextPrimary)
                    }
                }
                Text(
                    text = "OriginOS / vivo 提示：在「电池 → 后台高耗电」中允许本应用无限制运行，可显著降低 com.vivo.pem 夜间清理风险。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MeshPalette.TextMuted,
                )
            }
        }
    }
}

@Composable
private fun MiniStatusBox(
    label: String,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val dotColor = if (active) MeshPalette.Emerald else MeshPalette.TextMuted
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(10.dp))
            .background(MeshPalette.CardElevated)
            .padding(vertical = 8.dp, horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(RoundedCornerShape(50))
                    .background(dotColor),
            )
            Text(
                text = label,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Medium,
                color = if (active) MeshPalette.TextPrimary else MeshPalette.TextMuted,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}
