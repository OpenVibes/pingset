package com.openvibes.pingset.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.openvibes.pingset.data.LocalPrefs
import com.openvibes.pingset.data.ThemeChoice


/** The Pingset design tokens (NATIVE-APPS.md "Look"). Flat, dark, teal. */
data class PingColors(
    val bg: Color,
    val surface: Color,
    val elevated: Color,
    val border: Color,
    val bubbleOwn: Color,
    val bubbleOwnBorder: Color,
    val bubbleOther: Color,
    val text: Color = Color(0xFFE6EDF3),
    val muted: Color = Color(0xFF8B949E),
    val accent: Color = Color(0xFF14B8A6),
    val accentPressed: Color = Color(0xFF0D9488),
    val accentSoft: Color = Color(0xFF14B8A6).copy(alpha = 0.14f),
    val onAccent: Color = Color(0xFF042420),
    val success: Color = Color(0xFF22C55E),
    val danger: Color = Color(0xFFEF4444),
    val warning: Color = Color(0xFFF59E0B),
)

val DarkPalette = PingColors(
    bg = Color(0xFF0E1114), surface = Color(0xFF15191F), elevated = Color(0xFF1C222B), border = Color(0xFF262E3A),
    bubbleOwn = Color(0xFF112A2A), bubbleOwnBorder = Color(0xFF1C4746), bubbleOther = Color(0xFF1C222B),
)
val MidnightPalette = PingColors(
    bg = Color(0xFF080A0D), surface = Color(0xFF0F1318), elevated = Color(0xFF161B22), border = Color(0xFF212832),
    bubbleOwn = Color(0xFF0D2323), bubbleOwnBorder = Color(0xFF173D3C), bubbleOther = Color(0xFF161B22),
)
val DimPalette = PingColors(
    bg = Color(0xFF141920), surface = Color(0xFF1B222C), elevated = Color(0xFF232B37), border = Color(0xFF2E3846),
    bubbleOwn = Color(0xFF153333), bubbleOwnBorder = Color(0xFF215250), bubbleOther = Color(0xFF232B37),
)

fun paletteFor(theme: ThemeChoice) = when (theme) {
    ThemeChoice.Dark -> DarkPalette
    ThemeChoice.Midnight -> MidnightPalette
    ThemeChoice.Dim -> DimPalette
}

val LocalPing = staticCompositionLocalOf { DarkPalette }
val LocalCompact = staticCompositionLocalOf { false }

/** Shorthand used across the UI: `ping.accent`, `ping.muted` … */
val ping: PingColors
    @Composable get() = LocalPing.current

@Composable
fun PingsetTheme(prefs: LocalPrefs, content: @Composable () -> Unit) {
    val p = paletteFor(prefs.theme)
    val scheme = darkColorScheme(
        primary = p.accent, onPrimary = p.onAccent, primaryContainer = p.accentSoft, onPrimaryContainer = p.text,
        secondary = p.accent, onSecondary = p.onAccent,
        background = p.bg, onBackground = p.text,
        surface = p.surface, onSurface = p.text, surfaceVariant = p.elevated, onSurfaceVariant = p.muted,
        surfaceContainerLowest = p.bg, surfaceContainerLow = p.surface, surfaceContainer = p.surface,
        surfaceContainerHigh = p.elevated, surfaceContainerHighest = p.elevated,
        outline = p.border, outlineVariant = p.border, error = p.danger, onError = Color.White,
        scrim = Color.Black,
    )
    val d = LocalDensity.current
    val density = Density(d.density, d.fontScale * prefs.textSize.scale)
    CompositionLocalProvider(
        LocalPing provides p,
        LocalCompact provides (prefs.density == com.openvibes.pingset.data.Density.Compact),
        LocalDensity provides density,
    ) {
        MaterialTheme(
            colorScheme = scheme,
            shapes = Shapes(
                extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
                small = androidx.compose.foundation.shape.RoundedCornerShape(6.dp),
                medium = androidx.compose.foundation.shape.RoundedCornerShape(9.dp),
                large = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
            ),
            content = content,
        )
    }
}
