package org.localmesh.router.feature.home.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.Cable
import androidx.compose.material.icons.rounded.CellTower
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import org.localmesh.router.core.Formatters
import org.localmesh.router.feature.home.HomeUiState
import org.localmesh.router.ui.components.EndpointRow
import org.localmesh.router.ui.components.SectionCard
import org.localmesh.router.ui.components.StatusPill
import org.localmesh.router.ui.theme.MeshPalette

@Composable
fun RelayTab(
    state: HomeUiState,
    onCopy: (label: String, text: String) -> Unit,
    onOpenHotspotSettings: () -> Unit,
) {
    val hotspotIp = state.network.hotspotIp ?: state.network.preferredClientIp
    val usbIp = state.network.usbTetherIp
    val esp32Snippet = Formatters.buildEsp32ConfigSnippet(
        hotspotIp = hotspotIp,
        proxyPort = state.settings.proxyPort,
        pacPort = state.settings.pacPort,
        upstreamIp = state.network.upstreamIp,
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // ESP32-S3 2.4GHz extender card
        item {
            SectionCard(
                title = "ESP32-S3 2.4G 穿墙延伸中继",
                subtitle = "给 ESP32 配网填入本机热点与软路由代理地址",
                icon = Icons.Rounded.CellTower,
                iconTint = MeshPalette.Amber,
                trailing = {
                    StatusPill(
                        label = if (state.network.hasHotspot) "热点已就绪" else "等待热点",
                        active = state.network.hasHotspot,
                        color = if (state.network.hasHotspot) MeshPalette.Emerald else MeshPalette.Amber,
                    )
                },
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MeshPalette.DeepBg,
                    border = BorderStroke(1.dp, MeshPalette.BorderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = esp32Snippet,
                        modifier = Modifier.padding(12.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MeshPalette.ElectricCyan,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = { onCopy("ESP32-S3 中继配置", esp32Snippet) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MeshPalette.ElectricCyan,
                            contentColor = MeshPalette.DeepBg,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "复制 ESP32 配置",
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("一键复制配置", fontWeight = FontWeight.SemiBold)
                    }
                    OutlinedButton(
                        onClick = onOpenHotspotSettings,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        border = BorderStroke(1.dp, MeshPalette.BorderSubtle),
                    ) {
                        Text("去开热点频段", color = MeshPalette.TextPrimary)
                    }
                }
            }
        }

        // USB-C direct tethering card
        item {
            SectionCard(
                title = "USB-C 有线共享满速模式",
                subtitle = "检测 rndis0 / ncm0 / usb0 接口状态",
                icon = Icons.Rounded.Usb,
                iconTint = if (state.network.hasUsbTether) MeshPalette.Emerald else MeshPalette.TextSecondary,
                trailing = {
                    StatusPill(
                        label = if (state.network.hasUsbTether) "已连接" else "未检测到",
                        active = state.network.hasUsbTether,
                    )
                },
            ) {
                if (usbIp != null) {
                    EndpointRow(
                        label = "USB-C 代理地址",
                        value = "$usbIp:${state.settings.proxyPort}",
                        badgeColor = MeshPalette.Emerald,
                        onCopy = { onCopy("USB-C 代理地址", "$usbIp:${state.settings.proxyPort}") },
                    )
                    EndpointRow(
                        label = "USB-C PAC 脚本",
                        value = "http://$usbIp:${state.settings.pacPort}/proxy.pac",
                        badgeColor = MeshPalette.ElectricCyan,
                        onCopy = { onCopy("USB-C PAC 地址", "http://$usbIp:${state.settings.pacPort}/proxy.pac") },
                    )
                } else {
                    Text(
                        text = "尚未检测到 USB 网络共享接口。用数据线连接电脑后，在手机「设置 → 个人热点 → USB 网络共享」开启即可获得最低延迟与满速转发。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MeshPalette.TextSecondary,
                    )
                }
            }
        }

        // Real-device tuning tips
        item {
            SectionCard(
                title = "Android 真机实测调优避坑",
                subtitle = "基于未 Root 旗舰真机 dumpsys 与 5G/2.4G 频谱实测结论",
                icon = Icons.Rounded.CellTower,
                iconTint = MeshPalette.Emerald,
            ) {
                GuideBlock(
                    title = "① 防 OEM 省电引擎凌晨断 Wi-Fi",
                    body = "部分 OEM 系统（如 OriginOS `com.vivo.pem`）默认开启「睡眠待机优化 + 低电模式」，夜间可能将 wlan0 强制切入仅扫描态。请关闭睡眠待机优化与低电模式，将本应用设为「允许后台高耗电」，并关闭 WLAN 助理自动切网。",
                )
                GuideBlock(
                    title = "② 5G 热点避开上游同频信道 · 桌面首选 USB-C",
                    body = "若上游 5GHz 校园网位于高信道（如 ch149–161），手机开启 5G 热点请选低信道（ch36–48）避开同频干扰；主力电脑直接插 USB-C 开启共享，实测 <1ms 满速且兼顾充电。",
                )
                GuideBlock(
                    title = "③ ESP32-S3 2.4G 锁死干净信道 (20MHz)",
                    body = "宿舍/办公楼 2.4GHz 常见 ch1/ch6 邻频拥挤，ESP32-S3 穿墙延伸中继建议锁定干净信道（如 ch11 / 2462 MHz）与 20MHz 频宽，切勿启用 40MHz。",
                )
            }
        }

        // Honest technical guidance card
        item {
            SectionCard(
                title = "实话选型指引：穿墙 vs 满速",
                icon = Icons.Rounded.Info,
                iconTint = MeshPalette.ElectricCyan,
            ) {
                GuideBlock(
                    title = "1. ESP32-S3 2.4GHz 延伸中继（穿墙覆盖）",
                    body = "适合阳台、隔墙房间、IoT 传感器或仅支持 2.4G 的低功耗设备补盲。受限于 ESP32 2.4G 单频半双工与芯片算力，实测吞吐通常在几 Mbps 至十余 Mbps 级别，不适合大文件下载或 4K 视频。",
                )
                GuideBlock(
                    title = "2. 手机 5GHz 热点直连（均衡推荐）",
                    body = "iQOO 11S / 现代骁龙旗舰支持硬件 STA+AP 并发，同房间直连手机 5G 热点并填入 PAC 地址，速度与功耗表现远胜 2.4G 二级中继。",
                )
                GuideBlock(
                    title = "3. USB-C 有线共享（满速低延迟）",
                    body = "给笔记本电脑传输超大文件或稳定游戏/远程开发时，直接插线开启 USB 网络共享，可彻底绕开无线干扰与热点发射功耗。",
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MeshPalette.CardElevated)
                        .padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Cable,
                        contentDescription = "无 Root 模式说明",
                        tint = MeshPalette.Amber,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "本机运行在免 Root 安全模式，所有终端通过 PAC（:${state.settings.pacPort}）或代理（:${state.settings.proxyPort}）接入，无需修改系统 iptables。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MeshPalette.TextSecondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun GuideBlock(
    title: String,
    body: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MeshPalette.CardElevated)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
            color = MeshPalette.TextPrimary,
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodySmall,
            color = MeshPalette.TextSecondary,
        )
    }
}
