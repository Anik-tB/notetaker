package com.anik.notetaker.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat

/** HyperOS-inspired palette: Xiaomi blue accent, soft grey canvas, white floating cards. */
object Hyper {
    val Blue = Color(0xFF0D84FF)
    val BlueDark = Color(0xFF3D9BFF)
}

private val Light = lightColorScheme(
    primary = Hyper.Blue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE3F0FF),
    onPrimaryContainer = Color(0xFF00468F),
    secondary = Color(0xFF6E7380),
    secondaryContainer = Color(0xFFEDEFF3),
    onSecondaryContainer = Color(0xFF1F2329),
    tertiary = Color(0xFFFF8A00),
    background = Color(0xFFF7F8FA),
    onBackground = Color(0xFF16181C),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF16181C),
    surfaceVariant = Color(0xFFF0F2F5),
    onSurfaceVariant = Color(0xFF4B5563),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF9FAFB),
    surfaceContainer = Color(0xFFF1F3F6),
    surfaceContainerHigh = Color(0xFFE8EBF0),
    surfaceContainerHighest = Color(0xFFE0E3E8),
    outline = Color(0xFFC4C8D2),
    outlineVariant = Color(0xFFE3E6EC),
    error = Color(0xFFE5484D),
)

private val Dark = darkColorScheme(
    primary = Hyper.BlueDark,
    onPrimary = Color.White,
    primaryContainer = Color(0xFF13355E),
    onPrimaryContainer = Color(0xFFD3E6FF),
    secondary = Color(0xFF9AA0AC),
    secondaryContainer = Color(0xFF2A2D33),
    onSecondaryContainer = Color(0xFFE6E8EC),
    tertiary = Color(0xFFFFA233),
    background = Color(0xFF0E0F11),
    onBackground = Color(0xFFECEDF0),
    surface = Color(0xFF1B1C1F),
    onSurface = Color(0xFFECEDF0),
    surfaceVariant = Color(0xFF232529),
    onSurfaceVariant = Color(0xFF9399A3),
    surfaceContainerLowest = Color(0xFF151618),
    surfaceContainerLow = Color(0xFF18191C),
    surfaceContainer = Color(0xFF1F2023),
    surfaceContainerHigh = Color(0xFF26282C),
    surfaceContainerHighest = Color(0xFF2E3035),
    outline = Color(0xFF4A4D55),
    outlineVariant = Color(0xFF2E3035),
    error = Color(0xFFFF6B6F),
)

private val HyperShapes = Shapes(
    extraSmall = RoundedCornerShape(12.dp),
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

private val base = Typography()
private val HyperType = base.copy(
    headlineLarge = base.headlineLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    headlineMedium = base.headlineMedium.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    headlineSmall = base.headlineSmall.copy(fontWeight = FontWeight.SemiBold),
    titleLarge = base.titleLarge.copy(fontWeight = FontWeight.SemiBold),
    titleMedium = base.titleMedium.copy(fontWeight = FontWeight.SemiBold),
    titleSmall = base.titleSmall.copy(fontWeight = FontWeight.SemiBold),
    labelLarge = base.labelLarge.copy(fontWeight = FontWeight.Medium),
    bodySmall = TextStyle(fontSize = 12.5.sp, lineHeight = 17.sp),
)

val LocalIsDark = staticCompositionLocalOf { false }

val isAppDark: Boolean
    @Composable
    get() = LocalIsDark.current

@Composable
fun isDarkUi(mode: Int): Boolean = when (mode) {
    1 -> false
    2 -> true
    else -> isSystemInDarkTheme()
}

@Composable
fun NoteTheme(mode: Int, content: @Composable () -> Unit) {
    val dark = isDarkUi(mode)
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }
    CompositionLocalProvider(LocalIsDark provides dark) {
        MaterialTheme(
            colorScheme = if (dark) Dark else Light,
            shapes = HyperShapes,
            typography = HyperType,
            content = content,
        )
    }
}
