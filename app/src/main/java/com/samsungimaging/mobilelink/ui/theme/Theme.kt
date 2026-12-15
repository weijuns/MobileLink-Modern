package com.samsungimaging.mobilelink.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.samsungimaging.mobilelink.model.AccentPalette
import com.samsungimaging.mobilelink.model.AppSettings
import com.samsungimaging.mobilelink.model.ThemeMode

private fun lightSchemeFor(palette: AccentPalette): ColorScheme = when (palette) {
    AccentPalette.GOOGLE_BLUE -> lightColorScheme(
        primary = Color(0xFF1A73E8),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFD3E3FD),
        onPrimaryContainer = Color(0xFF041E49),
        secondary = Color(0xFF4F5E78),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFD8E4F8),
        onSecondaryContainer = Color(0xFF0F1D32),
        tertiary = Color(0xFF006D5B),
        onTertiary = Color.White,
        tertiaryContainer = Color(0xFFBCECE0),
        onTertiaryContainer = Color(0xFF00201A),
        background = Color(0xFFF8F9FD),
        onBackground = Color(0xFF191C20),
        surface = Color(0xFFF8F9FD),
        onSurface = Color(0xFF191C20),
        surfaceVariant = Color(0xFFE1E6F0),
        onSurfaceVariant = Color(0xFF44474E),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFF1F4FA),
        surfaceContainer = Color(0xFFEBEEF6),
        surfaceContainerHigh = Color(0xFFE4E8F1),
        outline = Color(0xFF74777F),
        outlineVariant = Color(0xFFC4C7D0)
    )
    AccentPalette.TEAL -> lightColorScheme(
        primary = Color(0xFF006A60),
        onPrimary = Color.White,
        primaryContainer = Color(0xFF9DF2E5),
        onPrimaryContainer = Color(0xFF00201C),
        secondary = Color(0xFF4A635F),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFCCE8E3),
        onSecondaryContainer = Color(0xFF05201C),
        background = Color(0xFFF5FAF8),
        onBackground = Color(0xFF171D1C),
        surface = Color(0xFFF5FAF8),
        onSurface = Color(0xFF171D1C),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFEFF5F3),
        surfaceContainer = Color(0xFFE9EFED),
        surfaceContainerHigh = Color(0xFFE3EAE8),
        outlineVariant = Color(0xFFBEC9C6)
    )
    AccentPalette.INDIGO -> lightColorScheme(
        primary = Color(0xFF4355B9),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFDEE0FF),
        onPrimaryContainer = Color(0xFF00105C),
        secondary = Color(0xFF5B5D72),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFE0E1F9),
        onSecondaryContainer = Color(0xFF181A2C),
        background = Color(0xFFFBF8FF),
        onBackground = Color(0xFF1B1B21),
        surface = Color(0xFFFBF8FF),
        onSurface = Color(0xFF1B1B21),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFF4F3FA),
        surfaceContainer = Color(0xFFEEEDF4),
        surfaceContainerHigh = Color(0xFFE8E7EF),
        outlineVariant = Color(0xFFC7C5D0)
    )
    AccentPalette.GREEN -> lightColorScheme(
        primary = Color(0xFF2E6B3E),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFB0F3BA),
        onPrimaryContainer = Color(0xFF00210B),
        secondary = Color(0xFF516351),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFD3E8D1),
        onSecondaryContainer = Color(0xFF0F1F11),
        background = Color(0xFFF6FBF4),
        onBackground = Color(0xFF181D18),
        surface = Color(0xFFF6FBF4),
        onSurface = Color(0xFF181D18),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFF0F5EE),
        surfaceContainer = Color(0xFFEAEFE8),
        surfaceContainerHigh = Color(0xFFE4EAE2),
        outlineVariant = Color(0xFFC1C9BF)
    )
    AccentPalette.ROSE -> lightColorScheme(
        primary = Color(0xFF9B3F60),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFFFD9E3),
        onPrimaryContainer = Color(0xFF3E001D),
        secondary = Color(0xFF74565F),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFFFD9E2),
        onSecondaryContainer = Color(0xFF2B151C),
        background = Color(0xFFFFF8F8),
        onBackground = Color(0xFF211A1C),
        surface = Color(0xFFFFF8F8),
        onSurface = Color(0xFF211A1C),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFFCF1F3),
        surfaceContainer = Color(0xFFF6EBED),
        surfaceContainerHigh = Color(0xFFF0E5E8),
        outlineVariant = Color(0xFFD5C2C6)
    )
    AccentPalette.AMBER -> lightColorScheme(
        primary = Color(0xFF984700),
        onPrimary = Color.White,
        primaryContainer = Color(0xFFFFDBC7),
        onPrimaryContainer = Color(0xFF321300),
        secondary = Color(0xFF765848),
        onSecondary = Color.White,
        secondaryContainer = Color(0xFFFFDBC7),
        onSecondaryContainer = Color(0xFF2B160B),
        background = Color(0xFFFFF8F5),
        onBackground = Color(0xFF221A15),
        surface = Color(0xFFFFF8F5),
        onSurface = Color(0xFF221A15),
        surfaceContainerLowest = Color.White,
        surfaceContainerLow = Color(0xFFFDF1EB),
        surfaceContainer = Color(0xFFF7EBE5),
        surfaceContainerHigh = Color(0xFFF1E5DF),
        outlineVariant = Color(0xFFD7C2B8)
    )
}

private fun darkSchemeFor(palette: AccentPalette): ColorScheme = when (palette) {
    AccentPalette.GOOGLE_BLUE -> darkColorScheme(
        primary = Color(0xFFA8C7FA),
        onPrimary = Color(0xFF062E6F),
        primaryContainer = Color(0xFF0842A0),
        onPrimaryContainer = Color(0xFFD3E3FD),
        secondary = Color(0xFFBDC8DC),
        onSecondary = Color(0xFF263142),
        secondaryContainer = Color(0xFF3A475B),
        onSecondaryContainer = Color(0xFFD8E4F8),
        tertiary = Color(0xFF81D5C3),
        onTertiary = Color(0xFF00382E),
        tertiaryContainer = Color(0xFF005143),
        onTertiaryContainer = Color(0xFFBCECE0),
        background = Color(0xFF111318),
        onBackground = Color(0xFFE2E2E9),
        surface = Color(0xFF111318),
        onSurface = Color(0xFFE2E2E9),
        surfaceContainerLowest = Color(0xFF0C0E13),
        surfaceContainerLow = Color(0xFF191C22),
        surfaceContainer = Color(0xFF1D2026),
        surfaceContainerHigh = Color(0xFF282B31),
        outlineVariant = Color(0xFF44474E)
    )
    AccentPalette.TEAL -> darkColorScheme(
        primary = Color(0xFF80D5C8),
        onPrimary = Color(0xFF003731),
        primaryContainer = Color(0xFF005048),
        onPrimaryContainer = Color(0xFF9DF2E5),
        secondary = Color(0xFFB1CCC7),
        onSecondary = Color(0xFF1C3531),
        secondaryContainer = Color(0xFF334B47),
        onSecondaryContainer = Color(0xFFCCE8E3),
        background = Color(0xFF0F1514),
        onBackground = Color(0xFFDFE4E2),
        surface = Color(0xFF0F1514),
        onSurface = Color(0xFFDFE4E2),
        surfaceContainerLow = Color(0xFF171D1C),
        surfaceContainer = Color(0xFF1B2120),
        surfaceContainerHigh = Color(0xFF252B2A),
        outlineVariant = Color(0xFF3F4947)
    )
    AccentPalette.INDIGO -> darkColorScheme(
        primary = Color(0xFFBAC3FF),
        onPrimary = Color(0xFF0D2389),
        primaryContainer = Color(0xFF2A3DA0),
        onPrimaryContainer = Color(0xFFDEE0FF),
        secondary = Color(0xFFC4C5DD),
        onSecondary = Color(0xFF2D2F42),
        secondaryContainer = Color(0xFF434559),
        onSecondaryContainer = Color(0xFFE0E1F9),
        background = Color(0xFF121319),
        onBackground = Color(0xFFE4E1E9),
        surface = Color(0xFF121319),
        onSurface = Color(0xFFE4E1E9),
        surfaceContainerLow = Color(0xFF1B1B21),
        surfaceContainer = Color(0xFF1F1F26),
        surfaceContainerHigh = Color(0xFF292A30),
        outlineVariant = Color(0xFF46464F)
    )
    AccentPalette.GREEN -> darkColorScheme(
        primary = Color(0xFF95D69F),
        onPrimary = Color(0xFF003915),
        primaryContainer = Color(0xFF135228),
        onPrimaryContainer = Color(0xFFB0F3BA),
        secondary = Color(0xFFB8CCB6),
        onSecondary = Color(0xFF243425),
        secondaryContainer = Color(0xFF3A4B3A),
        onSecondaryContainer = Color(0xFFD3E8D1),
        background = Color(0xFF101510),
        onBackground = Color(0xFFE0E4DD),
        surface = Color(0xFF101510),
        onSurface = Color(0xFFE0E4DD),
        surfaceContainerLow = Color(0xFF181D18),
        surfaceContainer = Color(0xFF1C211C),
        surfaceContainerHigh = Color(0xFF262B26),
        outlineVariant = Color(0xFF414941)
    )
    AccentPalette.ROSE -> darkColorScheme(
        primary = Color(0xFFFFB0C9),
        onPrimary = Color(0xFF600F32),
        primaryContainer = Color(0xFF7D2748),
        onPrimaryContainer = Color(0xFFFFD9E3),
        secondary = Color(0xFFE3BDC7),
        onSecondary = Color(0xFF422931),
        secondaryContainer = Color(0xFF5A3F48),
        onSecondaryContainer = Color(0xFFFFD9E2),
        background = Color(0xFF191114),
        onBackground = Color(0xFFEFDFE2),
        surface = Color(0xFF191114),
        onSurface = Color(0xFFEFDFE2),
        surfaceContainerLow = Color(0xFF211A1C),
        surfaceContainer = Color(0xFF251E20),
        surfaceContainerHigh = Color(0xFF30282A),
        outlineVariant = Color(0xFF514347)
    )
    AccentPalette.AMBER -> darkColorScheme(
        primary = Color(0xFFFFB68D),
        onPrimary = Color(0xFF522300),
        primaryContainer = Color(0xFF743500),
        onPrimaryContainer = Color(0xFFFFDBC7),
        secondary = Color(0xFFE6BEAA),
        onSecondary = Color(0xFF432B1D),
        secondaryContainer = Color(0xFF5C4132),
        onSecondaryContainer = Color(0xFFFFDBC7),
        background = Color(0xFF19120E),
        onBackground = Color(0xFFF0DFD8),
        surface = Color(0xFF19120E),
        onSurface = Color(0xFFF0DFD8),
        surfaceContainerLow = Color(0xFF221A15),
        surfaceContainer = Color(0xFF261E19),
        surfaceContainerHigh = Color(0xFF312823),
        outlineVariant = Color(0xFF52443C)
    )
}

private val MobileLinkTypography = Typography(
    headlineMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 26.sp,
        lineHeight = 32.sp,
        letterSpacing = (-0.2).sp
    ),
    titleLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp
    ),
    titleMedium = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    bodyLarge = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelLarge = TextStyle(
        fontWeight = FontWeight.SemiBold,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp
    )
)

@Composable
fun MobileLinkTheme(
    settings: AppSettings,
    content: @Composable () -> Unit
) {
    val isDark = when (settings.themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    val context = LocalContext.current
    val baseScheme = when {
        settings.dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (isDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        isDark -> darkSchemeFor(settings.accentPalette)
        else -> lightSchemeFor(settings.accentPalette)
    }

    val finalScheme = if (isDark && settings.pureBlackDark) {
        baseScheme.copy(
            background = Color.Black,
            surface = Color.Black,
            surfaceContainerLowest = Color.Black,
            surfaceContainerLow = Color(0xFF0D0E11),
            surfaceContainer = Color(0xFF15171B),
            surfaceContainerHigh = Color(0xFF1F2127)
        )
    } else {
        baseScheme
    }

    MaterialTheme(
        colorScheme = finalScheme,
        typography = MobileLinkTypography,
        content = content
    )
}
