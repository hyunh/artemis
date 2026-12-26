package hyunh.artemis.host.ui

import androidx.compose.foundation.LocalScrollbarStyle
import androidx.compose.foundation.ScrollbarStyle
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Colors with a meaning of their own, beyond the roles of Material's color scheme. */
object HostColors {
    val success = Color(0xFF17804A)
    val info = Color(0xFF2563C9)
    val warning = Color(0xFFB45309)
    val danger = Color(0xFFC92A2A)
    val neutral = Color(0xFF667085)
    val violet = Color(0xFF7446C7)

    /** The line and fill over the selected node on the screenshot. */
    val highlight = Color(0xFF1E88E5)

    /** The outline of a window without a screenshot. */
    val windowOutline = Color(0xFF98A2B3)
}

private val COLORS = lightColorScheme(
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
    error = HostColors.danger,
    errorContainer = Color(0xFFFDECEC),
    onErrorContainer = Color(0xFF8C1D1D),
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

private val SCROLLBAR = ScrollbarStyle(
    minimalHeight = 24.dp,
    thickness = 8.dp,
    shape = RoundedCornerShape(4.dp),
    hoverDurationMillis = 200,
    unhoverColor = Color(0x2E1D2433),
    hoverColor = Color(0x731D2433),
)

/** The look of the whole Host: colors, text sizes and scrollbars. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HostTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = COLORS, typography = TYPOGRAPHY) {
        CompositionLocalProvider(
            LocalScrollbarStyle provides SCROLLBAR,
            // Tints hovered and focused rows in the main color; the default gray muddies the selected row.
            LocalRippleConfiguration provides RippleConfiguration(color = COLORS.primary),
            LocalTextStyle provides TYPOGRAPHY.bodyMedium.copy(color = COLORS.onSurface),
            content = content,
        )
    }
}
