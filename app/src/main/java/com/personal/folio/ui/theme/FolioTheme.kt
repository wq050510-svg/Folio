package com.personal.folio.ui.theme

import android.app.Activity
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.personal.folio.domain.model.ThemeMode

@Immutable
data class FolioColors(
    val background: Color,
    val surface: Color,
    val divider: Color,
    val textPrimary: Color,
    val textSecondary: Color,
    val textMuted: Color,
    val accent: Color,
    val editorialAccent: Color,
    val isDark: Boolean
)

val DaylightPaperColors = FolioColors(
    background = Color(0xFFFAF8F4),
    surface = Color(0xFFF3F0E8),
    divider = Color(0xFFE5E0D5),
    textPrimary = Color(0xFF1C1B19),
    textSecondary = Color(0xFF5C5852),
    textMuted = Color(0xFF8C877E),
    accent = Color(0xFF1F4E3D),
    editorialAccent = Color(0xFFA8382B),
    isDark = false
)

val CharcoalDuskColors = FolioColors(
    background = Color(0xFF18181A),
    surface = Color(0xFF222225),
    divider = Color(0xFF2F2F33),
    textPrimary = Color(0xFFE5E3DC),
    textSecondary = Color(0xFF9E9B94),
    textMuted = Color(0xFF6F6D67),
    accent = Color(0xFF4D8B74),
    editorialAccent = Color(0xFFC95B4E),
    isDark = true
)

val BedtimeOledColors = FolioColors(
    background = Color(0xFF000000),
    surface = Color(0xFF0E0E0F),
    divider = Color(0xFF1E1E20),
    textPrimary = Color(0xFFB5B2AA),
    textSecondary = Color(0xFF78756E),
    textMuted = Color(0xFF4F4D48),
    accent = Color(0xFF467A67),
    editorialAccent = Color(0xFFA64B40),
    isDark = true
)

fun folioColorsFor(mode: ThemeMode): FolioColors = when (mode) {
    ThemeMode.DAYLIGHT_PAPER -> DaylightPaperColors
    ThemeMode.CHARCOAL_DUSK -> CharcoalDuskColors
    ThemeMode.BEDTIME_OLED -> BedtimeOledColors
}

val LocalFolioColors = staticCompositionLocalOf { DaylightPaperColors }
val LocalFolioFontSizeSp = staticCompositionLocalOf { 16.5f }

object FolioTheme {
    val colors: FolioColors
        @Composable get() = LocalFolioColors.current

    val bodyFontSizeSp: Float
        @Composable get() = LocalFolioFontSizeSp.current
}

private fun buildEditorialTypography(bodySizeSp: Float): Typography {
    return Typography(
        displayLarge = TextStyle(
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.Bold,
            fontSize = 34.sp,
            lineHeight = 40.sp,
            letterSpacing = (-0.5).sp
        ),
        headlineLarge = TextStyle(
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.Bold,
            fontSize = 26.sp,
            lineHeight = 34.sp,
            letterSpacing = (-0.25).sp
        ),
        headlineMedium = TextStyle(
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.SemiBold,
            fontSize = 21.sp,
            lineHeight = 29.sp
        ),
        titleLarge = TextStyle(
            fontFamily = FontFamily.Serif,
            fontWeight = FontWeight.SemiBold,
            fontSize = 18.sp,
            lineHeight = 26.sp
        ),
        titleMedium = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Medium,
            fontSize = 16.sp,
            lineHeight = 23.sp
        ),
        bodyLarge = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Normal,
            fontSize = bodySizeSp.sp,
            lineHeight = (bodySizeSp * 1.72f).sp
        ),
        bodyMedium = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Normal,
            fontSize = 14.5.sp,
            lineHeight = 22.sp
        ),
        labelLarge = TextStyle(
            fontFamily = FontFamily.SansSerif,
            fontWeight = FontWeight.Medium,
            fontSize = 13.sp,
            lineHeight = 18.sp
        ),
        labelMedium = TextStyle(
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Medium,
            fontSize = 11.5.sp,
            lineHeight = 16.sp,
            letterSpacing = 0.5.sp
        ),
        labelSmall = TextStyle(
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Normal,
            fontSize = 11.sp,
            lineHeight = 15.sp,
            letterSpacing = 0.4.sp
        )
    )
}

@Composable
fun FolioEditorialTheme(
    themeMode: ThemeMode = ThemeMode.DAYLIGHT_PAPER,
    fontSizeSp: Float = 16.5f,
    content: @Composable () -> Unit
) {
    val folioColors = folioColorsFor(themeMode)
    val colorScheme = if (folioColors.isDark) {
        darkColorScheme(
            primary = folioColors.accent,
            onPrimary = folioColors.background,
            secondary = folioColors.editorialAccent,
            onSecondary = folioColors.textPrimary,
            background = folioColors.background,
            onBackground = folioColors.textPrimary,
            surface = folioColors.surface,
            onSurface = folioColors.textPrimary,
            surfaceVariant = folioColors.surface,
            onSurfaceVariant = folioColors.textSecondary,
            outline = folioColors.divider,
            outlineVariant = folioColors.divider,
            error = folioColors.editorialAccent,
            onError = folioColors.textPrimary
        )
    } else {
        lightColorScheme(
            primary = folioColors.accent,
            onPrimary = Color(0xFFFAF8F4),
            secondary = folioColors.editorialAccent,
            onSecondary = Color(0xFFFAF8F4),
            background = folioColors.background,
            onBackground = folioColors.textPrimary,
            surface = folioColors.surface,
            onSurface = folioColors.textPrimary,
            surfaceVariant = folioColors.surface,
            onSurfaceVariant = folioColors.textSecondary,
            outline = folioColors.divider,
            outlineVariant = folioColors.divider,
            error = folioColors.editorialAccent,
            onError = Color(0xFFFAF8F4)
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                window.statusBarColor = folioColors.background.toArgb()
                window.navigationBarColor = folioColors.background.toArgb()
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !folioColors.isDark
                controller.isAppearanceLightNavigationBars = !folioColors.isDark
            }
        }
    }

    CompositionLocalProvider(
        LocalFolioColors provides folioColors,
        LocalFolioFontSizeSp provides fontSizeSp
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = buildEditorialTypography(fontSizeSp),
            content = content
        )
    }
}
