package org.localmesh.router.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object MeshPalette {
    val DeepBg = Color(0xFF070B16)
    val CardSurface = Color(0xFF10192E)
    val CardElevated = Color(0xFF16223D)
    val BorderSubtle = Color(0xFF223254)
    val ElectricCyan = Color(0xFF38BDF8)
    val CyanDim = Color(0xFF0C4A6E)
    val Emerald = Color(0xFF34D399)
    val EmeraldDim = Color(0xFF064E3B)
    val Amber = Color(0xFFFBBF24)
    val AmberDim = Color(0xFF451A03)
    val CoralError = Color(0xFFF87171)
    val CoralDim = Color(0xFF450A0A)
    val TextPrimary = Color(0xFFE2E8F0)
    val TextSecondary = Color(0xFF94A3B8)
    val TextMuted = Color(0xFF64748B)
}

private val LocalMeshDarkColorScheme = darkColorScheme(
    primary = MeshPalette.ElectricCyan,
    onPrimary = Color(0xFF031726),
    primaryContainer = MeshPalette.CyanDim,
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = MeshPalette.Emerald,
    onSecondary = Color(0xFF022C22),
    secondaryContainer = MeshPalette.EmeraldDim,
    onSecondaryContainer = Color(0xFFA7F3D0),
    tertiary = MeshPalette.Amber,
    onTertiary = Color(0xFF271202),
    background = MeshPalette.DeepBg,
    onBackground = MeshPalette.TextPrimary,
    surface = MeshPalette.DeepBg,
    onSurface = MeshPalette.TextPrimary,
    surfaceVariant = MeshPalette.CardSurface,
    onSurfaceVariant = MeshPalette.TextSecondary,
    surfaceContainerLowest = MeshPalette.DeepBg,
    surfaceContainerLow = Color(0xFF0B1222),
    surfaceContainer = MeshPalette.CardSurface,
    surfaceContainerHigh = MeshPalette.CardElevated,
    surfaceContainerHighest = Color(0xFF1C2B4D),
    outline = MeshPalette.BorderSubtle,
    outlineVariant = Color(0xFF1B2845),
    error = MeshPalette.CoralError,
    onError = Color(0xFF2D0505),
    errorContainer = MeshPalette.CoralDim,
    onErrorContainer = Color(0xFFFECACA),
)

@Composable
fun AppTheme(
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = LocalMeshDarkColorScheme,
        content = content,
    )
}
