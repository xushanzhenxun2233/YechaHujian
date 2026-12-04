package com.medivault.app.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.medivault.app.util.ThemeMode

val MediTeal = Color(0xFF0F766E)
val MediTealLight = Color(0xFFCCFBF1)
val MediTealDark = Color(0xFF115E59)
val MediBlue = Color(0xFF0369A1)
val MediAmber = Color(0xFFD97706)
val MediAmberBg = Color(0xFFFEF3C7)
val MediRose = Color(0xFFBE123C)
val MediSurfaceBg = Color(0xFFF4F7F6)
val MediCardBg = Color(0xFFFFFFFF)
val MediTextPrimary = Color(0xFF0F172A)
val MediTextSecondary = Color(0xFF475569)

private val MediLightColorScheme = lightColorScheme(
    primary = MediTeal,
    onPrimary = Color.White,
    primaryContainer = MediTealLight,
    onPrimaryContainer = MediTealDark,
    secondary = MediBlue,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFE0F2FE),
    onSecondaryContainer = Color(0xFF0C4A6E),
    tertiary = MediAmber,
    onTertiary = Color.White,
    tertiaryContainer = MediAmberBg,
    onTertiaryContainer = Color(0xFF78350F),
    background = MediSurfaceBg,
    onBackground = MediTextPrimary,
    surface = MediCardBg,
    onSurface = MediTextPrimary,
    surfaceVariant = Color(0xFFE2ECEA),
    onSurfaceVariant = MediTextSecondary,
    error = MediRose,
    onError = Color.White
)

private val MediDarkColorScheme = darkColorScheme(
    primary = Color(0xFF2DD4BF),
    onPrimary = Color(0xFF042F2E),
    primaryContainer = Color(0xFF134E4A),
    onPrimaryContainer = Color(0xFFCCFBF1),
    secondary = Color(0xFF38BDF8),
    onSecondary = Color(0xFF082F49),
    secondaryContainer = Color(0xFF0C4A6E),
    onSecondaryContainer = Color(0xFFE0F2FE),
    tertiary = Color(0xFFFBBF24),
    onTertiary = Color(0xFF451A03),
    tertiaryContainer = Color(0xFF78350F),
    onTertiaryContainer = Color(0xFFFEF3C7),
    background = Color(0xFF0B1315),
    onBackground = Color(0xFFE2E8F0),
    surface = Color(0xFF142023),
    onSurface = Color(0xFFE2E8F0),
    surfaceVariant = Color(0xFF1E2F33),
    onSurfaceVariant = Color(0xFF94A3B8),
    error = Color(0xFFFB7185),
    onError = Color(0xFF4C0519)
)

@Composable
fun MediVaultTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val useDarkTheme = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !useDarkTheme
                controller.isAppearanceLightNavigationBars = !useDarkTheme
            }
        }
    }

    MaterialTheme(
        colorScheme = if (useDarkTheme) MediDarkColorScheme else MediLightColorScheme,
        content = content
    )
}
