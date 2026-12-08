package com.vaultgram

import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Ink = Color(0xFF090D16)

private val VaultShapes = Shapes(
    extraSmall = RoundedCornerShape(14.dp), small = RoundedCornerShape(12.dp), medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(24.dp), extraLarge = RoundedCornerShape(28.dp)
)

private val VaultType = Typography().let { t ->
    t.copy(
        displaySmall = t.displaySmall.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-1).sp),
        headlineMedium = t.headlineMedium.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp),
        headlineSmall = t.headlineSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
        titleLarge = t.titleLarge.copy(fontWeight = FontWeight.Bold),
        titleMedium = t.titleMedium.copy(fontWeight = FontWeight.SemiBold),
        bodyLarge = t.bodyLarge.copy(fontWeight = FontWeight.Medium, fontSize = 15.sp),
        labelLarge = t.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    )
}

@Composable fun VaultTheme(content: @Composable () -> Unit) {
    val dark = when (Look.mode) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
    val ac = Look.accents[Look.accent].second
    val scheme = if (dark) {
        val black = Look.amoled
        val bg = if (black) Color.Black else Ink
        val card = if (black) Color(0xFF0E0E10) else Color(0xFF121826)
        val raised = if (black) Color(0xFF17171A) else Color(0xFF1A2233)
        val high = if (black) Color(0xFF202024) else Color(0xFF222C40)
        darkColorScheme(
            primary = ac, onPrimary = Ink, primaryContainer = lerp(ac, bg, .72f), onPrimaryContainer = lerp(ac, Color.White, .65f),
            secondary = Indigo, secondaryContainer = lerp(ac, bg, .78f), onSecondaryContainer = lerp(ac, Color.White, .65f),
            background = bg, onBackground = Color(0xFFE8ECF5), surface = bg, onSurface = Color(0xFFE8ECF5),
            surfaceVariant = raised, onSurfaceVariant = Color(0xFF98A2B8),
            surfaceContainerLowest = bg, surfaceContainerLow = card, surfaceContainer = card,
            surfaceContainerHigh = raised, surfaceContainerHighest = high,
            outline = Color(0xFF3A465E), outlineVariant = Color(0xFF232C40)
        )
    } else {
        val p = lerp(ac, Color.Black, .32f)
        lightColorScheme(
            primary = p, onPrimary = Color.White, primaryContainer = lerp(ac, Color.White, .80f), onPrimaryContainer = lerp(ac, Color.Black, .62f),
            secondary = Indigo, secondaryContainer = lerp(ac, Color.White, .82f), onSecondaryContainer = lerp(ac, Color.Black, .62f),
            background = Color(0xFFF4F6FB), onBackground = Color(0xFF111726), surface = Color(0xFFF4F6FB), onSurface = Color(0xFF111726),
            surfaceVariant = Color(0xFFE9EDF6), onSurfaceVariant = Color(0xFF5A647A),
            surfaceContainerLowest = Color.White, surfaceContainerLow = Color.White, surfaceContainer = Color.White,
            surfaceContainerHigh = Color.White, surfaceContainerHighest = Color(0xFFE9EDF6),
            outline = Color(0xFFB9C1D3), outlineVariant = Color(0xFFDDE2EE)
        )
    }
    val activity = LocalContext.current as? ComponentActivity
    SideEffect {
        // status/navigation bar icons follow the in-app theme, not only the system one
        val style = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT) { dark }
        activity?.enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }
    MaterialTheme(colorScheme = scheme, shapes = VaultShapes, typography = VaultType, content = content)
}
