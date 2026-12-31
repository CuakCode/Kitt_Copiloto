package com.copiloto.core.designsystem

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Paletas de alta legibilidad para conducción. OLED_CLASSIC conserva exactamente los
 * colores previos de la aplicación (fondo negro, acento #00E5C3, tarjetas #101010, etc.).
 */
enum class AppPalette(
    val id: String,
    val displayName: String,
    val isLight: Boolean,
    val backgroundArgb: Long,
    val surfaceArgb: Long,
    val surfaceVariantArgb: Long,
    val surfaceAltArgb: Long,
    val dividerArgb: Long,
    val outlineArgb: Long,
    val primaryArgb: Long,
    val onPrimaryArgb: Long,
    val onBackgroundArgb: Long,
    val onSurfaceArgb: Long,
    val onSurfaceVariantArgb: Long,
    val mutedArgb: Long,
    val successArgb: Long,
    val warningArgb: Long,
    val errorArgb: Long,
    val infoArgb: Long,
    val attentionArgb: Long,
    val panelVoiceArgb: Long,
    val panelSettingsArgb: Long,
    val panelDiagnosticsArgb: Long,
    val panelCommandsArgb: Long,
    val panelStopArgb: Long,
    val panelStartArgb: Long,
) {
    OLED_CLASSIC(
        id = "oled_classic",
        displayName = "OLED actual",
        isLight = false,
        backgroundArgb = 0xFF000000,
        surfaceArgb = 0xFF101010,
        surfaceVariantArgb = 0xFF1A1A1A,
        surfaceAltArgb = 0xFF0C0C0C,
        dividerArgb = 0xFF262626,
        outlineArgb = 0xFF3A3A3A,
        primaryArgb = 0xFF00E5C3,
        onPrimaryArgb = 0xFF000000,
        onBackgroundArgb = 0xFFFFFFFF,
        onSurfaceArgb = 0xFFFFFFFF,
        onSurfaceVariantArgb = 0xFFCFD8DC,
        mutedArgb = 0xFF9E9E9E,
        successArgb = 0xFF00E5C3,
        warningArgb = 0xFFFFC857,
        errorArgb = 0xFFFF5252,
        infoArgb = 0xFF4FC3F7,
        attentionArgb = 0xFFFF9800,
        panelVoiceArgb = 0xFF00E5C3,
        panelSettingsArgb = 0xFFB0BEC5,
        panelDiagnosticsArgb = 0xFFFFC857,
        panelCommandsArgb = 0xFF66BB6A,
        panelStopArgb = 0xFFFF5252,
        panelStartArgb = 0xFF69F0AE,
    ),
    AMBER_NIGHT(
        id = "amber_night",
        displayName = "Ámbar nocturno",
        isLight = false,
        backgroundArgb = 0xFF000000,
        surfaceArgb = 0xFF141008,
        surfaceVariantArgb = 0xFF1E1710,
        surfaceAltArgb = 0xFF0F0C07,
        dividerArgb = 0xFF2E2416,
        outlineArgb = 0xFF5D4E3A,
        primaryArgb = 0xFFFFB74D,
        onPrimaryArgb = 0xFF000000,
        onBackgroundArgb = 0xFFFFF8E1,
        onSurfaceArgb = 0xFFFFF8E1,
        onSurfaceVariantArgb = 0xFFD7CCC8,
        mutedArgb = 0xFFA1887F,
        successArgb = 0xFF66BB6A,
        warningArgb = 0xFFFF9800,
        errorArgb = 0xFFFF5252,
        infoArgb = 0xFF64B5F6,
        attentionArgb = 0xFFFF7043,
        panelVoiceArgb = 0xFF4DD0E1,
        panelSettingsArgb = 0xFFB0BEC5,
        panelDiagnosticsArgb = 0xFFFFB74D,
        panelCommandsArgb = 0xFF81C784,
        panelStopArgb = 0xFFEF5350,
        panelStartArgb = 0xFFA5D6A7,
    ),
    ICE_CYAN(
        id = "ice_cyan",
        displayName = "Cian hielo",
        isLight = false,
        backgroundArgb = 0xFF000000,
        surfaceArgb = 0xFF071018,
        surfaceVariantArgb = 0xFF0E1B26,
        surfaceAltArgb = 0xFF050C12,
        dividerArgb = 0xFF163041,
        outlineArgb = 0xFF25485A,
        primaryArgb = 0xFF22D3EE,
        onPrimaryArgb = 0xFF000000,
        onBackgroundArgb = 0xFFE0F7FA,
        onSurfaceArgb = 0xFFE0F7FA,
        onSurfaceVariantArgb = 0xFFB0BEC5,
        mutedArgb = 0xFF78909C,
        successArgb = 0xFF4ADE80,
        warningArgb = 0xFFFACC15,
        errorArgb = 0xFFFB7185,
        infoArgb = 0xFF60A5FA,
        attentionArgb = 0xFFFB923C,
        panelVoiceArgb = 0xFF22D3EE,
        panelSettingsArgb = 0xFFB0BEC5,
        panelDiagnosticsArgb = 0xFFFACC15,
        panelCommandsArgb = 0xFF4ADE80,
        panelStopArgb = 0xFFFB7185,
        panelStartArgb = 0xFF86EFAC,
    ),
    RADAR_GREEN(
        id = "radar_green",
        displayName = "Verde radar",
        isLight = false,
        backgroundArgb = 0xFF000000,
        surfaceArgb = 0xFF06110A,
        surfaceVariantArgb = 0xFF0C1E12,
        surfaceAltArgb = 0xFF040C06,
        dividerArgb = 0xFF173B22,
        outlineArgb = 0xFF285B36,
        primaryArgb = 0xFF22C55E,
        onPrimaryArgb = 0xFF000000,
        onBackgroundArgb = 0xFFE8F5E9,
        onSurfaceArgb = 0xFFE8F5E9,
        onSurfaceVariantArgb = 0xFFB9C7BC,
        mutedArgb = 0xFF8AA38F,
        successArgb = 0xFFA3E635,
        warningArgb = 0xFFFACC15,
        errorArgb = 0xFFFB7185,
        infoArgb = 0xFF38BDF8,
        attentionArgb = 0xFFFDBA74,
        panelVoiceArgb = 0xFF22D3EE,
        panelSettingsArgb = 0xFFB0BEC5,
        panelDiagnosticsArgb = 0xFFFACC15,
        panelCommandsArgb = 0xFF4ADE80,
        panelStopArgb = 0xFFFB7185,
        panelStartArgb = 0xFFA3E635,
    ),
    NIGHT_VIOLET(
        id = "night_violet",
        displayName = "Violeta noche",
        isLight = false,
        backgroundArgb = 0xFF000000,
        surfaceArgb = 0xFF100A18,
        surfaceVariantArgb = 0xFF1A1226,
        surfaceAltArgb = 0xFF0A0610,
        dividerArgb = 0xFF2B1F3D,
        outlineArgb = 0xFF4A3A63,
        primaryArgb = 0xFFC4B5FD,
        onPrimaryArgb = 0xFF000000,
        onBackgroundArgb = 0xFFF3E8FF,
        onSurfaceArgb = 0xFFF3E8FF,
        onSurfaceVariantArgb = 0xFFD1C4E9,
        mutedArgb = 0xFF9E8FB2,
        successArgb = 0xFF4ADE80,
        warningArgb = 0xFFFBBF24,
        errorArgb = 0xFFFB7185,
        infoArgb = 0xFF60A5FA,
        attentionArgb = 0xFFFDBA74,
        panelVoiceArgb = 0xFF22D3EE,
        panelSettingsArgb = 0xFFB0BEC5,
        panelDiagnosticsArgb = 0xFFFBBF24,
        panelCommandsArgb = 0xFF4ADE80,
        panelStopArgb = 0xFFFB7185,
        panelStartArgb = 0xFF86EFAC,
    ),
    DAY_HIGH_CONTRAST(
        id = "day_high_contrast",
        displayName = "Día (alto contraste)",
        isLight = true,
        backgroundArgb = 0xFFF6F7F9,
        surfaceArgb = 0xFFFFFFFF,
        surfaceVariantArgb = 0xFFEEF1F5,
        surfaceAltArgb = 0xFFE8ECF2,
        dividerArgb = 0xFFD5DBE3,
        outlineArgb = 0xFF8A94A3,
        primaryArgb = 0xFF0B57D0,
        onPrimaryArgb = 0xFFFFFFFF,
        onBackgroundArgb = 0xFF111418,
        onSurfaceArgb = 0xFF111418,
        onSurfaceVariantArgb = 0xFF3C4652,
        mutedArgb = 0xFF5C6673,
        successArgb = 0xFF137333,
        warningArgb = 0xFF9A4A00,
        errorArgb = 0xFFC62828,
        infoArgb = 0xFF1565C0,
        attentionArgb = 0xFFB45309,
        panelVoiceArgb = 0xFF00695C,
        panelSettingsArgb = 0xFF455A64,
        panelDiagnosticsArgb = 0xFF9A4A00,
        panelCommandsArgb = 0xFF2E7D32,
        panelStopArgb = 0xFFC62828,
        panelStartArgb = 0xFF1B5E20,
    );

    val background: Color get() = Color(backgroundArgb)
    val surface: Color get() = Color(surfaceArgb)
    val surfaceVariant: Color get() = Color(surfaceVariantArgb)
    val surfaceAlt: Color get() = Color(surfaceAltArgb)
    val divider: Color get() = Color(dividerArgb)
    val outline: Color get() = Color(outlineArgb)
    val primary: Color get() = Color(primaryArgb)
    val onPrimary: Color get() = Color(onPrimaryArgb)
    val onBackground: Color get() = Color(onBackgroundArgb)
    val onSurface: Color get() = Color(onSurfaceArgb)
    val onSurfaceVariant: Color get() = Color(onSurfaceVariantArgb)
    val muted: Color get() = Color(mutedArgb)
    val success: Color get() = Color(successArgb)
    val warning: Color get() = Color(warningArgb)
    val error: Color get() = Color(errorArgb)
    val info: Color get() = Color(infoArgb)
    val attention: Color get() = Color(attentionArgb)
    val panelVoice: Color get() = Color(panelVoiceArgb)
    val panelSettings: Color get() = Color(panelSettingsArgb)
    val panelDiagnostics: Color get() = Color(panelDiagnosticsArgb)
    val panelCommands: Color get() = Color(panelCommandsArgb)
    val panelStop: Color get() = Color(panelStopArgb)
    val panelStart: Color get() = Color(panelStartArgb)

    /** 5 colores de los círculos superiores de HomeScreen (siempre distintos entre sí). */
    val homePanelColorsArgb: List<Long>
        get() = listOf(panelVoiceArgb, panelSettingsArgb, panelDiagnosticsArgb, panelCommandsArgb, panelStopArgb)

    fun toColorScheme(): ColorScheme {
        val scheme = if (isLight) {
            lightColorScheme(
                primary = primary,
                onPrimary = onPrimary,
                secondary = info,
                onSecondary = Color(bestOnArgb(infoArgb)),
                tertiary = warning,
                onTertiary = Color(bestOnArgb(warningArgb)),
                background = background,
                onBackground = onBackground,
                surface = surface,
                onSurface = onSurface,
                surfaceVariant = surfaceVariant,
                onSurfaceVariant = onSurfaceVariant,
                outline = outline,
                outlineVariant = divider,
                error = error,
                onError = Color(bestOnArgb(errorArgb)),
            )
        } else {
            darkColorScheme(
                primary = primary,
                onPrimary = onPrimary,
                secondary = info,
                onSecondary = Color(bestOnArgb(infoArgb)),
                tertiary = warning,
                onTertiary = Color(bestOnArgb(warningArgb)),
                background = background,
                onBackground = onBackground,
                surface = surface,
                onSurface = onSurface,
                surfaceVariant = surfaceVariant,
                onSurfaceVariant = onSurfaceVariant,
                outline = outline,
                outlineVariant = divider,
                error = error,
                onError = Color(bestOnArgb(errorArgb)),
            )
        }
        return scheme
    }

    companion object {
        val DEFAULT: AppPalette = OLED_CLASSIC

        /** Cualquier ID desconocido o antiguo cae de forma segura a OLED_CLASSIC. */
        fun fromId(raw: String?): AppPalette =
            entries.firstOrNull { it.id.equals(raw?.trim(), ignoreCase = true) } ?: DEFAULT
    }
}

val LocalAppPalette = staticCompositionLocalOf { AppPalette.OLED_CLASSIC }

@Composable
fun KittTheme(palette: AppPalette, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalAppPalette provides palette) {
        androidx.compose.material3.MaterialTheme(
            colorScheme = palette.toColorScheme(),
            content = content,
        )
    }
}

private fun bestOnArgb(argb: Long): Long = if (relativeLuminance(argb) > 0.45) 0xFF000000 else 0xFFFFFFFF

fun relativeLuminance(argb: Long): Double {
    val r = ((argb shr 16) and 0xFF) / 255.0
    val g = ((argb shr 8) and 0xFF) / 255.0
    val b = (argb and 0xFF) / 255.0
    fun lin(c: Double): Double = if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
    return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)
}

fun contrastRatio(foregroundArgb: Long, backgroundArgb: Long): Double {
    val l1 = relativeLuminance(foregroundArgb)
    val l2 = relativeLuminance(backgroundArgb)
    val hi = maxOf(l1, l2)
    val lo = minOf(l1, l2)
    return (hi + 0.05) / (lo + 0.05)
}
