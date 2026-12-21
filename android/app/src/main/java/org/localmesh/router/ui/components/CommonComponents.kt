package org.localmesh.router.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.alexzhirkevich.qrose.rememberQrCodePainter
import org.localmesh.router.core.Formatters
import org.localmesh.router.core.RoutingMode
import org.localmesh.router.ui.theme.MeshPalette

@Composable
fun SectionCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTint: Color = MeshPalette.ElectricCyan,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = MeshPalette.CardSurface,
        border = BorderStroke(1.dp, MeshPalette.BorderSubtle),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (title != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.weight(1f),
                    ) {
                        if (icon != null) {
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(iconTint.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = title,
                                    tint = iconTint,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            Spacer(modifier = Modifier.width(10.dp))
                        }
                        Column {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MeshPalette.TextPrimary,
                            )
                            if (!subtitle.isNullOrBlank()) {
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MeshPalette.TextSecondary,
                                )
                            }
                        }
                    }
                    if (trailing != null) {
                        trailing()
                    }
                }
            }
            content()
        }
    }
}

@Composable
fun StatusPill(
    label: String,
    active: Boolean,
    color: Color = if (active) MeshPalette.Emerald else MeshPalette.TextMuted,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(color),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = color,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun EndpointRow(
    label: String,
    value: String,
    badgeColor: Color = MeshPalette.ElectricCyan,
    onCopy: () -> Unit,
    onShowQr: (() -> Unit)? = null,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MeshPalette.CardElevated,
        border = BorderStroke(1.dp, MeshPalette.BorderSubtle.copy(alpha = 0.7f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = badgeColor,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    color = MeshPalette.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (onShowQr != null) {
                IconButton(onClick = onShowQr) {
                    Icon(
                        imageVector = Icons.Rounded.QrCode2,
                        contentDescription = "显示 $label 二维码",
                        tint = MeshPalette.ElectricCyan,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            IconButton(onClick = onCopy) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = "复制 $label",
                    tint = MeshPalette.TextSecondary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
fun QrCodeDialog(
    title: String,
    subtitle: String,
    payload: String,
    onCopy: () -> Unit,
    onDismiss: () -> Unit,
) {
    val qrPainter = rememberQrCodePainter(data = payload)
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MeshPalette.CardSurface,
        title = {
            Text(
                text = title,
                color = MeshPalette.TextPrimary,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
        },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = Color.White,
                ) {
                    Image(
                        painter = qrPainter,
                        contentDescription = "$title 二维码",
                        modifier = Modifier
                            .size(220.dp)
                            .padding(14.dp),
                    )
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MeshPalette.TextSecondary,
                    textAlign = TextAlign.Center,
                )
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MeshPalette.CardElevated,
                ) {
                    Text(
                        text = payload,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MeshPalette.ElectricCyan,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onCopy) {
                Text("复制内容", color = MeshPalette.ElectricCyan)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = MeshPalette.TextSecondary)
            }
        },
    )
}

@Composable
fun RoutingModeSelector(
    selected: RoutingMode,
    onSelect: (RoutingMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MeshPalette.DeepBg,
        border = BorderStroke(1.dp, MeshPalette.BorderSubtle),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(5.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            RoutingMode.entries.chunked(2).forEach { rowItems ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    rowItems.forEach { mode ->
                        val isSelected = mode == selected
                        val bgColor = when {
                            !isSelected -> MeshPalette.CardElevated.copy(alpha = 0.5f)
                            mode == RoutingMode.FOREIGN_APPS -> MeshPalette.Emerald
                            mode == RoutingMode.BYPASS_CN -> MeshPalette.ElectricCyan
                            mode == RoutingMode.GLOBAL -> Color(0xFF818CF8)
                            else -> MeshPalette.Amber
                        }
                        val fgColor = if (isSelected) MeshPalette.DeepBg else MeshPalette.TextSecondary
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(bgColor)
                                .clickable { onSelect(mode) }
                                .padding(vertical = 9.dp, horizontal = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = mode.label,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                color = fgColor,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun InviteFriendDialog(
    clientIp: String,
    webPort: Int,
    ssidInput: String,
    passInput: String,
    savedSsid: String,
    savedPass: String,
    onSsidChange: (String) -> Unit,
    onPassChange: (String) -> Unit,
    onSaveHotspot: () -> Unit,
    onCopy: (label: String, text: String) -> Unit,
    onDismiss: () -> Unit,
) {
    val meshVerseUrl = "http://$clientIp:$webPort/"
    val shortDomainUrl = "http://mesh.local:$webPort"
    val voiceHttpsUrl = "https://$clientIp:7443/"
    val meshQrPainter = rememberQrCodePainter(data = meshVerseUrl)
    val wifiPayload = if (savedSsid.isNotBlank()) Formatters.buildWifiQrPayload(savedSsid, savedPass) else null
    val wifiQrPainter = wifiPayload?.let { rememberQrCodePainter(data = it) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MeshPalette.CardSurface,
        title = {
            Text(
                text = "极速拉朋友入网（双码免装 App）",
                color = MeshPalette.TextPrimary,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Step 1: Wi-Fi QR
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MeshPalette.CardElevated,
                    border = BorderStroke(1.dp, MeshPalette.BorderSubtle),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "步骤 1 · 扫码直连手机热点（免输密码）",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MeshPalette.ElectricCyan,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        OutlinedTextField(
                            value = ssidInput,
                            onValueChange = onSsidChange,
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("热点名称（SSID）") },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                        )
                        OutlinedTextField(
                            value = passInput,
                            onValueChange = onPassChange,
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("热点密码（开放热点留空）") },
                            singleLine = true,
                            shape = RoundedCornerShape(10.dp),
                        )
                        Button(
                            onClick = onSaveHotspot,
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MeshPalette.CyanDim,
                                contentColor = MeshPalette.ElectricCyan,
                            ),
                        ) {
                            Text("保存并生成 Wi-Fi 二维码", fontWeight = FontWeight.Medium)
                        }
                        if (wifiQrPainter != null) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = Color.White,
                            ) {
                                Image(
                                    painter = wifiQrPainter,
                                    contentDescription = "热点 Wi-Fi 二维码",
                                    modifier = Modifier
                                        .size(180.dp)
                                        .padding(12.dp),
                                )
                            }
                            Text(
                                text = "已绑定热点：$savedSsid",
                                style = MaterialTheme.typography.labelSmall,
                                color = MeshPalette.Emerald,
                            )
                        }
                    }
                }

                // Step 2: MeshVerse QR
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MeshPalette.CardElevated,
                    border = BorderStroke(1.dp, MeshPalette.Emerald.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "步骤 2 · 扫码秒进迷你互联网（MeshVerse）",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MeshPalette.Emerald,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = Color.White,
                        ) {
                            Image(
                                painter = meshQrPainter,
                                contentDescription = "MeshVerse 入口二维码",
                                modifier = Modifier
                                    .size(190.dp)
                                    .padding(12.dp),
                            )
                        }
                        EndpointRow(
                            label = "免记 IP 短域名（mDNS）",
                            value = shortDomainUrl,
                            badgeColor = MeshPalette.Emerald,
                            onCopy = { onCopy("短域名入口", shortDomainUrl) },
                        )
                        EndpointRow(
                            label = "直连 IP 入口",
                            value = meshVerseUrl,
                            badgeColor = MeshPalette.ElectricCyan,
                            onCopy = { onCopy("直连入口", meshVerseUrl) },
                        )
                        EndpointRow(
                            label = "HTTPS 语音对讲入口",
                            value = voiceHttpsUrl,
                            badgeColor = MeshPalette.Amber,
                            onCopy = { onCopy("HTTPS 语音入口", voiceHttpsUrl) },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onCopy("短域名入口", shortDomainUrl) }) {
                Text("复制短域名", color = MeshPalette.Emerald)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("完成", color = MeshPalette.TextSecondary)
            }
        },
    )
}
