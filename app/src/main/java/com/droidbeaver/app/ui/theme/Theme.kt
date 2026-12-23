package com.droidbeaver.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import com.droidbeaver.app.model.AccentPreset
import com.droidbeaver.app.model.AppLanguage
import com.droidbeaver.app.model.ThemeMode
import com.droidbeaver.app.ui.LocalAppStrings
import com.droidbeaver.app.ui.stringsFor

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
    val sqlComment: Color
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
    nullText = Color(0xFF7A7E85),
    editorBg = Color(0xFF18191C),
    sqlKeyword = Color(0xFFCF8E6D),
    sqlFunction = Color(0xFF56A8F5),
    sqlString = Color(0xFF6AAB73),
    sqlNumber = Color(0xFF2AACB8),
    sqlComment = Color(0xFF7A7E85)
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
    nullText = Color(0xFF94A3B8),
    editorBg = Color(0xFFFFFFFF),
    sqlKeyword = Color(0xFFB45309),
    sqlFunction = Color(0xFF1D4ED8),
    sqlString = Color(0xFF15803D),
    sqlNumber = Color(0xFF0E7490),
    sqlComment = Color(0xFF64748B)
)

val LocalIdePalette = staticCompositionLocalOf { DarkIdePalette }

object IdeColors {
    val Background: Color @Composable get() = LocalIdePalette.current.background
    val Surface: Color @Composable get() = LocalIdePalette.current.surface
    val SurfaceVariant: Color @Composable get() = LocalIdePalette.current.surfaceVariant
    val AltRow: Color @Composable get() = LocalIdePalette.current.altRow
    val Border: Color @Composable get() = LocalIdePalette.current.border
    val Primary: Color @Composable get() = LocalIdePalette.current.primary
    val PrimaryContainer: Color @Composable get() = LocalIdePalette.current.primaryContainer
    val OnSurface: Color @Composable get() = LocalIdePalette.current.onSurface
    val OnSurfaceMuted: Color @Composable get() = LocalIdePalette.current.onSurfaceMuted
    val Success: Color @Composable get() = LocalIdePalette.current.success
    val Warning: Color @Composable get() = LocalIdePalette.current.warning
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
    val accent = Color(accentPreset.hex)
    val base = if (darkTheme) DarkIdePalette else LightIdePalette
    val palette = base.copy(
        primary = accent,
        primaryContainer = accent.copy(alpha = if (darkTheme) 0.28f else 0.16f)
    )

    val colorScheme = if (darkTheme) {
        darkColorScheme(
            primary = palette.primary,
            onPrimary = Color.White,
            primaryContainer = palette.primaryContainer,
            onPrimaryContainer = Color(0xFFE6EEFF),
            secondary = palette.success,
            onSecondary = Color.White,
            background = palette.background,
            onBackground = palette.onSurface,
            surface = palette.surface,
            onSurface = palette.onSurface,
            surfaceVariant = palette.surfaceVariant,
            onSurfaceVariant = palette.onSurfaceMuted,
            outline = palette.border,
            error = palette.error,
            onError = Color.White
        )
    } else {
        lightColorScheme(
            primary = palette.primary,
            onPrimary = Color.White,
            primaryContainer = palette.primaryContainer,
            onPrimaryContainer = Color(0xFF1E293B),
            secondary = palette.success,
            onSecondary = Color.White,
            background = palette.background,
            onBackground = palette.onSurface,
            surface = palette.surface,
            onSurface = palette.onSurface,
            surfaceVariant = palette.surfaceVariant,
            onSurfaceVariant = palette.onSurfaceMuted,
            outline = palette.border,
            error = palette.error,
            onError = Color.White
        )
    }

    CompositionLocalProvider(
        LocalIdePalette provides palette,
        LocalAppStrings provides stringsFor(language)
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content
        )
    }
}
