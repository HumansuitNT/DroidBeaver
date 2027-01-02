package com.droidbeaver.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.droidbeaver.app.model.AccentPreset
import com.droidbeaver.app.model.AppLanguage
import com.droidbeaver.app.model.ThemeMode
import com.droidbeaver.app.ui.LocalAppStrings
import com.droidbeaver.app.ui.stringsFor

private val DarkOnAccentInk = Color(0xFF111318)

/**
 * Picks dark ink on bright fills (e.g., Amber, Emerald, Warning) and white on darker fills
 * to maintain readable WCAG AA contrast.
 */
fun contrastingOnColor(background: Color): Color =
    if (background.luminance() > 0.25f) DarkOnAccentInk else Color.White

@Immutable
data class IdePalette(
    val background: Color,
    val surface: Color,
    val surfaceVariant: Color,
    val altRow: Color,
    val border: Color,
    val primary: Color,
    val primaryContainer: Color,
    val onSurface: Color,
    val onSurfaceMuted: Color,
    val success: Color,
    val warning: Color,
    val error: Color,
    val nullText: Color,
    val editorBg: Color,
    val sqlKeyword: Color,
    val sqlFunction: Color,
    val sqlString: Color,
    val sqlNumber: Color,
    val sqlComment: Color,
    val onPrimary: Color = Color.White,
    val onWarning: Color = DarkOnAccentInk
)

val DarkIdePalette = IdePalette(
    background = Color(0xFF1E1F22),
    surface = Color(0xFF2B2D30),
    surfaceVariant = Color(0xFF33363B),
    altRow = Color(0xFF232529),
    border = Color(0xFF43454A),
    primary = Color(0xFF3574F0),
    primaryContainer = Color(0xFF264073),
    onSurface = Color(0xFFDFE1E5),
    onSurfaceMuted = Color(0xFF9DA0A8),
    success = Color(0xFF57A64A),
    warning = Color(0xFFE0A82E),
    error = Color(0xFFE5534B),
    nullText = Color(0xFF969BA6),
    editorBg = Color(0xFF18191C),
    sqlKeyword = Color(0xFFCF8E6D),
    sqlFunction = Color(0xFF56A8F5),
    sqlString = Color(0xFF6AAB73),
    sqlNumber = Color(0xFF2AACB8),
    sqlComment = Color(0xFF9197A3),
    onPrimary = Color.White,
    onWarning = DarkOnAccentInk
)

val LightIdePalette = IdePalette(
    background = Color(0xFFF5F6F8),
    surface = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFFE9ECF2),
    altRow = Color(0xFFFAFAFC),
    border = Color(0xFFD0D5DD),
    primary = Color(0xFF2563EB),
    primaryContainer = Color(0xFFDBEAFE),
    onSurface = Color(0xFF1A1D23),
    onSurfaceMuted = Color(0xFF5A6270),
    success = Color(0xFF2E7D32),
    warning = Color(0xFFD97706),
    error = Color(0xFFDC2626),
    nullText = Color(0xFF64748B),
    editorBg = Color(0xFFFFFFFF),
    sqlKeyword = Color(0xFFB45309),
    sqlFunction = Color(0xFF1D4ED8),
    sqlString = Color(0xFF15803D),
    sqlNumber = Color(0xFF0E7490),
    sqlComment = Color(0xFF526074),
    onPrimary = Color.White,
    onWarning = DarkOnAccentInk
)

val LocalIdePalette = compositionLocalOf { DarkIdePalette }

object IdeColors {
    val Background: Color @Composable get() = LocalIdePalette.current.background
    val Surface: Color @Composable get() = LocalIdePalette.current.surface
    val SurfaceVariant: Color @Composable get() = LocalIdePalette.current.surfaceVariant
    val AltRow: Color @Composable get() = LocalIdePalette.current.altRow
    val Border: Color @Composable get() = LocalIdePalette.current.border
    val Primary: Color @Composable get() = LocalIdePalette.current.primary
    val OnPrimary: Color @Composable get() = LocalIdePalette.current.onPrimary
    val PrimaryContainer: Color @Composable get() = LocalIdePalette.current.primaryContainer
    val OnSurface: Color @Composable get() = LocalIdePalette.current.onSurface
    val OnSurfaceMuted: Color @Composable get() = LocalIdePalette.current.onSurfaceMuted
    val Success: Color @Composable get() = LocalIdePalette.current.success
    val Warning: Color @Composable get() = LocalIdePalette.current.warning
    val OnWarning: Color @Composable get() = LocalIdePalette.current.onWarning
    val Error: Color @Composable get() = LocalIdePalette.current.error
    val NullText: Color @Composable get() = LocalIdePalette.current.nullText
    val EditorBg: Color @Composable get() = LocalIdePalette.current.editorBg

    val SqlKeyword: Color @Composable get() = LocalIdePalette.current.sqlKeyword
    val SqlFunction: Color @Composable get() = LocalIdePalette.current.sqlFunction
    val SqlString: Color @Composable get() = LocalIdePalette.current.sqlString
    val SqlNumber: Color @Composable get() = LocalIdePalette.current.sqlNumber
    val SqlComment: Color @Composable get() = LocalIdePalette.current.sqlComment
}

@Composable
fun DroidBeaverTheme(
    themeMode: ThemeMode = ThemeMode.DARK,
    accentPreset: AccentPreset = AccentPreset.BLUE,
    language: AppLanguage = AppLanguage.RU,
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
    }
    val palette = remember(darkTheme, accentPreset) {
        val accent = Color(accentPreset.hex)
        val base = if (darkTheme) DarkIdePalette else LightIdePalette
        base.copy(
            primary = accent,
            onPrimary = contrastingOnColor(accent),
            primaryContainer = accent.copy(alpha = if (darkTheme) 0.28f else 0.16f),
            onWarning = contrastingOnColor(base.warning)
        )
    }

    val colorScheme = remember(darkTheme, palette) {
        if (darkTheme) {
            darkColorScheme(
                primary = palette.primary,
                onPrimary = palette.onPrimary,
                primaryContainer = palette.primaryContainer,
                onPrimaryContainer = Color(0xFFE6EEFF),
                secondary = palette.success,
                onSecondary = contrastingOnColor(palette.success),
                background = palette.background,
                onBackground = palette.onSurface,
                surface = palette.surface,
                onSurface = palette.onSurface,
                surfaceVariant = palette.surfaceVariant,
                onSurfaceVariant = palette.onSurfaceMuted,
                surfaceContainerLowest = palette.editorBg,
                surfaceContainerLow = palette.background,
                surfaceContainer = palette.altRow,
                surfaceContainerHigh = palette.surface,
                surfaceContainerHighest = palette.surfaceVariant,
                outline = palette.border,
                error = palette.error,
                onError = Color.White
            )
        } else {
            lightColorScheme(
                primary = palette.primary,
                onPrimary = palette.onPrimary,
                primaryContainer = palette.primaryContainer,
                onPrimaryContainer = Color(0xFF1E293B),
                secondary = palette.success,
                onSecondary = contrastingOnColor(palette.success),
                background = palette.background,
                onBackground = palette.onSurface,
                surface = palette.surface,
                onSurface = palette.onSurface,
                surfaceVariant = palette.surfaceVariant,
                onSurfaceVariant = palette.onSurfaceMuted,
                surfaceContainerLowest = palette.surface,
                surfaceContainerLow = palette.altRow,
                surfaceContainer = palette.background,
                surfaceContainerHigh = Color(0xFFEFF2F7),
                surfaceContainerHighest = palette.surfaceVariant,
                outline = palette.border,
                error = palette.error,
                onError = Color.White
            )
        }
    }

    val appStrings = remember(language) { stringsFor(language) }

    CompositionLocalProvider(
        LocalIdePalette provides palette,
        LocalAppStrings provides appStrings
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content
        )
    }
}
