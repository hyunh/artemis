package hyunh.artemis.host.ui

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The themes to pick from. */
enum class Theme {
    /** Light or dark as the OS is, following it when it changes. */
    System,
    Light,
    Dark,
}

/** Whether this theme is dark right now. */
@Composable
@ReadOnlyComposable
fun Theme.isDark(): Boolean = when (this) {
    Theme.System -> isSystemInDarkTheme()
    Theme.Light -> false
    Theme.Dark -> true
}

/** Colors with a meaning of their own, beyond the roles of Material's color scheme. */
@Immutable
class HostColors(
    val success: Color,
    val info: Color,
    val warning: Color,
    val danger: Color,
    val neutral: Color,
    val violet: Color,
    /** The line and fill over the selected node on the screenshot. */
    val highlight: Color,
    /** The outline of a window without a screenshot. */
    val windowOutline: Color,
    val json: JsonColors,
)

private val LIGHT_HOST_COLORS = HostColors(
    success = Color(0xFF17804A),
    info = Color(0xFF2563C9),
    warning = Color(0xFFB45309),
    danger = Color(0xFFC92A2A),
    neutral = Color(0xFF667085),
    violet = Color(0xFF7446C7),
    highlight = Color(0xFF1E88E5),
    windowOutline = Color(0xFF98A2B3),
    json = JsonColors(key = Color(0xFF1C4FA8), string = Color(0xFF17724A), number = Color(0xFFB04A00), literal = Color(0xFF7446C7)),
)

private val DARK_HOST_COLORS = HostColors(
    success = Color(0xFF5CCB8F),
    info = Color(0xFF7DB0FF),
    warning = Color(0xFFF0AE5B),
    danger = Color(0xFFFF8A85),
    neutral = Color(0xFF9AA4B5),
    violet = Color(0xFFBFA0FA),
    // The screenshot under it is as bright as in the light theme.
    highlight = Color(0xFF1E88E5),
    windowOutline = Color(0xFF7A8496),
    json = JsonColors(key = Color(0xFF8DB8FF), string = Color(0xFF7FD6A4), number = Color(0xFFF3B36B), literal = Color(0xFFC5A9FB)),
)

private val LocalHostColors = staticCompositionLocalOf { LIGHT_HOST_COLORS }

val hostColors: HostColors
    @Composable @ReadOnlyComposable get() = LocalHostColors.current

private val LIGHT = lightColorScheme(
    primary = Color(0xFF2F5BD3),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE4ECFE),
    onPrimaryContainer = Color(0xFF1C3D9B),
    // The selected row, tab or menu item.
    secondaryContainer = Color(0xFFE4ECFE),
    onSecondaryContainer = Color(0xFF1C3D9B),
    tertiaryContainer = Color(0xFFFFF1D6),
    onTertiaryContainer = Color(0xFF8A4B08),
    background = Color.White,
    onBackground = Color(0xFF1D2433),
    surface = Color.White,
    onSurface = Color(0xFF1D2433),
    // Table headers, input fields and code.
    surfaceVariant = Color(0xFFF4F6F9),
    onSurfaceVariant = Color(0xFF5B667A),
    // The left menu.
    surfaceContainerLow = Color(0xFFF7F8FB),
    surfaceContainer = Color.White,
    surfaceContainerHigh = Color(0xFFEDF0F5),
    outline = Color(0xFFCBD2DD),
    outlineVariant = Color(0xFFE4E8EE),
    error = LIGHT_HOST_COLORS.danger,
    errorContainer = Color(0xFFFDECEC),
    onErrorContainer = Color(0xFF8C1D1D),
)

private val DARK = darkColorScheme(
    primary = Color(0xFF6E9BFF),
    onPrimary = Color(0xFF0B1730),
    primaryContainer = Color(0xFF223358),
    onPrimaryContainer = Color(0xFFC9D9FF),
    secondaryContainer = Color(0xFF223358),
    onSecondaryContainer = Color(0xFFC9D9FF),
    tertiaryContainer = Color(0xFF46361B),
    onTertiaryContainer = Color(0xFFF6CD8C),
    background = Color(0xFF161920),
    onBackground = Color(0xFFE3E7EE),
    surface = Color(0xFF161920),
    onSurface = Color(0xFFE3E7EE),
    surfaceVariant = Color(0xFF1E222B),
    onSurfaceVariant = Color(0xFF9AA4B5),
    surfaceContainerLow = Color(0xFF101319),
    // Menus, which float above the rest.
    surfaceContainer = Color(0xFF232833),
    surfaceContainerHigh = Color(0xFF20242E),
    outline = Color(0xFF414959),
    outlineVariant = Color(0xFF2A2F3B),
    error = DARK_HOST_COLORS.danger,
    errorContainer = Color(0xFF3A1F22),
    onErrorContainer = Color(0xFFFFC9C5),
)

/** Sized for a desktop tool read up close: 13sp text, tighter than Material's defaults for touch screens. */
private val TYPOGRAPHY = Typography(
    titleLarge = TextStyle(fontSize = 17.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 14.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 13.sp, lineHeight = 20.sp),
    bodyMedium = TextStyle(fontSize = 13.sp, lineHeight = 18.sp),
    bodySmall = TextStyle(fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium),
    labelMedium = TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
    labelSmall = TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium),
)

private fun scrollbar(color: Color) = ScrollbarStyle(
    minimalHeight = 24.dp,
    thickness = 8.dp,
    shape = RoundedCornerShape(4.dp),
    hoverDurationMillis = 200,
    unhoverColor = color.copy(alpha = 0.18f),
    hoverColor = color.copy(alpha = 0.45f),
)

/** The look of the whole Host, light or [dark]: colors, text sizes and scrollbars. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostTheme(dark: Boolean = false, content: @Composable () -> Unit) {
    val colors = if (dark) DARK else LIGHT
    MaterialTheme(colorScheme = colors, typography = TYPOGRAPHY) {
        CompositionLocalProvider(
            LocalHostColors provides if (dark) DARK_HOST_COLORS else LIGHT_HOST_COLORS,
            LocalScrollbarStyle provides remember(colors) { scrollbar(colors.onSurface) },
            // Tints hovered and focused rows in the main color; the default gray muddies the selected row.
            LocalRippleConfiguration provides RippleConfiguration(color = colors.primary),
            LocalTextStyle provides TYPOGRAPHY.bodyMedium.copy(color = colors.onSurface),
            content = content,
        )
    }
}
