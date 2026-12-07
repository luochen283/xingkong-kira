package dev.planetarium.sky.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

val AbyssBackground = Color(0xFF04060D)

private val ObservatoryDarkColors = darkColorScheme(
    primary = Color(0xFF8BE9FD),
    onPrimary = Color(0xFF04060D),
    secondary = Color(0xFFF6D992),
    onSecondary = Color(0xFF1A1405),
    background = AbyssBackground,
    onBackground = Color(0xFFE2EAF6),
    surface = Color(0xFF0A1020),
    onSurface = Color(0xFFE2EAF6),
    surfaceVariant = Color(0xFF111A30),
    onSurfaceVariant = Color(0xFFB8C7DF),
    outline = Color(0xFF2D3E61),
    error = Color(0xFFFF8A80),
)

private val StarlightPaperLightColors = lightColorScheme(
    primary = Color(0xFF0B4F6C),
    onPrimary = Color(0xFFFFFFFF),
    secondary = Color(0xFF7A5413),
    onSecondary = Color(0xFFFFFFFF),
    background = Color(0xFFF4F6FA),
    onBackground = Color(0xFF0E1726),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0E1726),
    surfaceVariant = Color(0xFFE7ECF5),
    onSurfaceVariant = Color(0xFF33435C),
    outline = Color(0xFF9AA9C2),
    error = Color(0xFFB3261E),
)

/**
 * PLAN.md Section 9.2: All font sizes strictly use `sp` (never `dp`) so 200% system font scale
 * expands cleanly without clipping.
 */
private val SkyTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 22.sp,
        lineHeight = 29.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    titleMedium = TextStyle(
        fontSize = 17.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
    ),
    bodyMedium = TextStyle(
        fontSize = 15.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySmall = TextStyle(
        fontSize = 13.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
    ),
)

@Composable
fun SkyTheme(
    darkTheme: Boolean = true,
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = if (darkTheme) ObservatoryDarkColors else StarlightPaperLightColors,
        typography = SkyTypography,
        content = content,
    )
}
