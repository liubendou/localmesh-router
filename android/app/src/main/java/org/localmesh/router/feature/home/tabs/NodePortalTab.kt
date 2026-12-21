package org.localmesh.router.feature.home.tabs

import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.AltRoute
import androidx.compose.material.icons.rounded.AutoFixHigh
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.VpnKey
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.localmesh.router.core.RouterNodeConfig
import org.localmesh.router.core.RoutingMode
import org.localmesh.router.feature.home.HomeUiState
import org.localmesh.router.feature.home.NodeEditorState
import org.localmesh.router.ui.components.RoutingModeSelector
import org.localmesh.router.ui.components.SectionCard
import org.localmesh.router.ui.components.StatusPill
import org.localmesh.router.ui.theme.MeshPalette

@Composable
fun NodePortalTab(
    state: HomeUiState,
    onSubscriptionUrlChange: (String) -> Unit,
    onFetchSubscription: () -> Unit,
    onSelectSubscriptionNode: (RouterNodeConfig) -> Unit,
    onRawImportChange: (String) -> Unit,
    onParseImport: () -> Unit,
    onEditorChange: ((NodeEditorState) -> NodeEditorState) -> Unit,
    onSaveAndReload: () -> Unit,
    onSelectRoutingMode: (RoutingMode) -> Unit,
    onToggleBlockAds: (Boolean) -> Unit,
    onCustomRulesChange: (String) -> Unit,
    onToggleCustomRulesExpanded: () -> Unit,
    onSaveCustomRules: () -> Unit,
    onPortalUrlChange: (String) -> Unit,
    onToggleKeepAlive: (Boolean) -> Unit,
    onProbePortalNow: () -> Unit,
) {
    val editor = state.nodeEditor

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // HTTPS Subscription fetcher & clickable node list
        item {
            SectionCard(
                title = "HTTPS 订阅一键拉取",
                subtitle = "仅接受 https:// 订阅，自动解码 Base64 并筛选 VLESS REALITY + XHTTP 节点",
                icon = Icons.Rounded.CloudDownload,
                iconTint = MeshPalette.ElectricCyan,
            ) {
                OutlinedTextField(
                    value = state.subscriptionUrlInput,
                    onValueChange = onSubscriptionUrlChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("订阅链接（https://）") },
                    placeholder = { Text("https://example.com/api/v1/client/subscribe?token=...") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp),
                )
                Button(
                    onClick = onFetchSubscription,
                    enabled = !state.isFetchingSubscription,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MeshPalette.ElectricCyan,
                        contentColor = MeshPalette.DeepBg,
                    ),
                ) {
                    if (state.isFetchingSubscription) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MeshPalette.DeepBg,
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.CloudDownload,
                            contentDescription = "拉取订阅",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = if (state.isFetchingSubscription) "正在拉取订阅…" else "拉取订阅并更新节点",
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                if (state.subscriptionSummary.isNotBlank()) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MeshPalette.CyanDim.copy(alpha = 0.45f),
                        border = BorderStroke(1.dp, MeshPalette.ElectricCyan.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = state.subscriptionSummary,
                            modifier = Modifier.padding(10.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MeshPalette.TextPrimary,
                        )
                    }
                }

                if (state.subscriptionNodes.isNotEmpty()) {
                    Text(
                        text = "可用节点（${state.subscriptionNodes.size} 个 · 点击切换并热重载）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MeshPalette.Emerald,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        state.subscriptionNodes.forEach { node ->
                            val isActive = state.settings.node.server == node.server &&
                                state.settings.node.port == node.port &&
                                state.settings.node.uuid == node.uuid
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectSubscriptionNode(node) },
                                shape = RoundedCornerShape(12.dp),
                                color = if (isActive) MeshPalette.EmeraldDim.copy(alpha = 0.5f) else MeshPalette.CardElevated,
                                border = BorderStroke(
                                    1.dp,
                                    if (isActive) MeshPalette.Emerald else MeshPalette.BorderSubtle.copy(alpha = 0.7f),
                                ),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = node.remark.ifBlank { "${node.server}:${node.port}" },
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            color = if (isActive) MeshPalette.Emerald else MeshPalette.TextPrimary,
                                        )
                                        Text(
                                            text = "${node.server}:${node.port}${if (node.sni.isNotBlank()) " · SNI ${node.sni}" else ""}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = MeshPalette.TextSecondary,
                                        )
                                    }
                                    if (isActive) {
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircle,
                                            contentDescription = "当前启用节点",
                                            tint = MeshPalette.Emerald,
                                            modifier = Modifier.size(20.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Import & Node fields
        item {
            SectionCard(
                title = "VLESS REALITY + XHTTP 节点",
                subtitle = "支持直接粘贴 vless:// 链接或 RouterConfig JSON",
                icon = Icons.Rounded.VpnKey,
            ) {
                OutlinedTextField(
                    value = editor.rawImportInput,
                    onValueChange = onRawImportChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("一键导入链接 / JSON") },
                    placeholder = { Text("vless://uuid@host:443?security=reality&sni=...#备注") },
                    minLines = 2,
                    maxLines = 4,
                    shape = RoundedCornerShape(12.dp),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onParseImport,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MeshPalette.ElectricCyan.copy(alpha = 0.6f)),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.AutoFixHigh,
                            contentDescription = "解析导入内容",
                            tint = MeshPalette.ElectricCyan,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("解析填充", color = MeshPalette.ElectricCyan)
                    }
                    Button(
                        onClick = onSaveAndReload,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MeshPalette.Emerald,
                            contentColor = MeshPalette.DeepBg,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Save,
                            contentDescription = "保存并热重载代理",
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("保存并热重载", fontWeight = FontWeight.SemiBold)
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editor.server,
                        onValueChange = { v -> onEditorChange { it.copy(server = v) } },
                        modifier = Modifier.weight(2f),
                        label = { Text("Server 地址") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                    )
                    OutlinedTextField(
                        value = editor.port,
                        onValueChange = { v -> onEditorChange { it.copy(port = v.filter(Char::isDigit)) } },
                        modifier = Modifier.weight(1f),
                        label = { Text("端口") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                    )
                }

                OutlinedTextField(
                    value = editor.uuid,
                    onValueChange = { v -> onEditorChange { it.copy(uuid = v) } },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("UUID") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editor.sni,
                        onValueChange = { v -> onEditorChange { it.copy(sni = v) } },
                        modifier = Modifier.weight(1f),
                        label = { Text("SNI") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                    )
                    OutlinedTextField(
                        value = editor.shortId,
                        onValueChange = { v -> onEditorChange { it.copy(shortId = v) } },
                        modifier = Modifier.weight(1f),
                        label = { Text("ShortID") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                    )
                }

                OutlinedTextField(
                    value = editor.pubkey,
                    onValueChange = { v -> onEditorChange { it.copy(pubkey = v) } },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("REALITY PublicKey (pbk)") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = editor.xhttpHost,
                        onValueChange = { v -> onEditorChange { it.copy(xhttpHost = v) } },
                        modifier = Modifier.weight(1f),
                        label = { Text("XHTTP Host") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                    )
                    OutlinedTextField(
                        value = editor.xhttpPath,
                        onValueChange = { v -> onEditorChange { it.copy(xhttpPath = v) } },
                        modifier = Modifier.weight(1f),
                        label = { Text("XHTTP Path") },
                        singleLine = true,
                        shape = RoundedCornerShape(10.dp),
                    )
                }
            }
        }

        // Smart routing rules & ad block
        item {
            SectionCard(
                title = "分流规则与广告拦截",
                subtitle = "同时作用于 :1080 代理与 :8088 动态 PAC（零 DNS 泄露）",
                icon = Icons.AutoMirrored.Rounded.AltRoute,
                iconTint = MeshPalette.Emerald,
            ) {
                RoutingModeSelector(
                    selected = state.settings.routingMode,
                    onSelect = onSelectRoutingMode,
                )
                Text(
                    text = state.settings.routingMode.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MeshPalette.TextSecondary,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "广告与追踪拦截（REJECT）",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MeshPalette.TextPrimary,
                        )
                        Text(
                            text = "命中常见广告/埋点域名直接拒绝连接",
                            style = MaterialTheme.typography.bodySmall,
                            color = MeshPalette.TextMuted,
                        )
                    }
                    Switch(
                        checked = state.settings.blockAds,
                        onCheckedChange = onToggleBlockAds,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MeshPalette.CardElevated)
                        .clickable(onClick = onToggleCustomRulesExpanded)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "自定义分流规则（优先级最高）",
                        style = MaterialTheme.typography.labelMedium,
                        color = MeshPalette.ElectricCyan,
                        fontWeight = FontWeight.Medium,
                    )
                    Icon(
                        imageVector = if (state.customRulesExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (state.customRulesExpanded) "收起自定义规则" else "展开自定义规则",
                        tint = MeshPalette.ElectricCyan,
                    )
                }

                AnimatedVisibility(visible = state.customRulesExpanded) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = state.customRulesInput,
                            onValueChange = onCustomRulesChange,
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("每行一条：DIRECT: / PROXY: / REJECT:") },
                            placeholder = { Text("DIRECT:example.edu.cn\nPROXY:openai.com\nREJECT:ads.example.com") },
                            minLines = 3,
                            maxLines = 6,
                            shape = RoundedCornerShape(10.dp),
                        )
                        OutlinedButton(
                            onClick = onSaveCustomRules,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, MeshPalette.Emerald.copy(alpha = 0.6f)),
                        ) {
                            Text("保存规则并热重载", color = MeshPalette.Emerald, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }

        // Campus portal probe & keepalive
        item {
            val probe = state.lastPortalProbe
            val statusLabel = when {
                probe == null -> "未探测"
                probe.captivePortal -> "需认证门户"
                probe.online -> "外网正常"
                else -> "未连通"
            }
            val statusColor = when {
                probe == null -> MeshPalette.TextMuted
                probe.captivePortal -> MeshPalette.Amber
                probe.online -> MeshPalette.Emerald
                else -> MeshPalette.CoralError
            }

            SectionCard(
                title = "校园网 / Captive Portal 门户保活",
                subtitle = "每 30 秒通过 Rust 套接字探测连通性，识别强制认证跳转",
                icon = Icons.Rounded.CloudDone,
                iconTint = statusColor,
                trailing = {
                    StatusPill(label = statusLabel, active = probe?.online == true, color = statusColor)
                },
            ) {
                OutlinedTextField(
                    value = state.portalUrlInput,
                    onValueChange = onPortalUrlChange,
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("探测 URL（204 接口）") },
                    singleLine = true,
                    shape = RoundedCornerShape(10.dp),
                )
                state.settings.portalHost?.let { host ->
                    Text(
                        text = "已自动加入硬直连白名单：$host",
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MeshPalette.Emerald,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "30 秒自动保活探测",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MeshPalette.TextPrimary,
                        )
                        Text(
                            text = if (state.keepAliveActive) "前台服务正在定时巡检" else "仅在前台服务运行时自动触发",
                            style = MaterialTheme.typography.bodySmall,
                            color = MeshPalette.TextMuted,
                        )
                    }
                    Switch(
                        checked = state.settings.portalKeepAliveEnabled,
                        onCheckedChange = onToggleKeepAlive,
                    )
                }

                Button(
                    onClick = onProbePortalNow,
                    enabled = !state.isProbingPortal,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MeshPalette.CyanDim,
                        contentColor = MeshPalette.ElectricCyan,
                    ),
                ) {
                    if (state.isProbingPortal) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MeshPalette.ElectricCyan,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                    }
                    Text("立即探测门户状态", fontWeight = FontWeight.Medium)
                }

                if (probe != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MeshPalette.CardElevated)
                            .padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = "HTTP ${probe.statusCode} · 延迟 ${probe.latencyMs} ms · 门户劫持：${if (probe.captivePortal) "是" else "否"}",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MeshPalette.TextPrimary,
                        )
                        if (probe.redirectUrl.isNotBlank()) {
                            Text(
                                text = "跳转地址：${probe.redirectUrl}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MeshPalette.Amber,
                            )
                        }
                    }
                }
            }
        }

        // Live Rust proxy logs
        item {
            SectionCard(
                title = "实时代理引擎日志",
                subtitle = "来自 libmesh_router.so 的最近运行输出",
                icon = Icons.Rounded.Terminal,
                iconTint = MeshPalette.Amber,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MeshPalette.DeepBg)
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    if (state.routerStatus.recentLogs.isEmpty()) {
                        Text(
                            text = "暂无日志输出，启动服务或发起代理请求后在此显示。",
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MeshPalette.TextMuted,
                        )
                    } else {
                        state.routerStatus.recentLogs.takeLast(40).forEach { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = if (line.contains("ERR", ignoreCase = true) || line.contains("error", ignoreCase = true)) {
                                    MeshPalette.CoralError
                                } else {
                                    MeshPalette.TextSecondary
                                },
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
            }
        }
    }
}
