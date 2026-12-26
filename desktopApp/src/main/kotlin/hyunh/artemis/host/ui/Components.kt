package hyunh.artemis.host.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** The height of buttons and input fields in a toolbar. */
val CONTROL_HEIGHT = 32.dp

/** The height of an item in a menu that drops down. */
val MENU_ITEM_HEIGHT = 34.dp

/** The corners of buttons, input fields and menu items. */
val CONTROL_SHAPE = RoundedCornerShape(7.dp)

/** The height of a header line above a list, table or panel. */
val HEADER_HEIGHT = 32.dp

private const val DISABLED_ALPHA = 0.45f

/** A toolbar button. A [primary] one is filled; use at most one on a screen, for its main action. */
@Composable
fun ToolButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    enabled: Boolean = true,
    primary: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        modifier = modifier.height(CONTROL_HEIGHT).alpha(if (enabled) 1f else DISABLED_ALPHA),
        enabled = enabled,
        shape = CONTROL_SHAPE,
        color = if (primary) colors.primary else colors.surface,
        contentColor = if (primary) colors.onPrimary else colors.onSurface,
        border = if (primary) null else BorderStroke(1.dp, colors.outline),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            icon?.let { Icon(it, null, Modifier.size(16.dp)) }
            Text(text, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            trailingIcon?.let { Icon(it, null, Modifier.size(14.dp)) }
        }
    }
}

/** A button of an icon alone. [description] says what it does to screen readers. */
@Composable
fun IconAction(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier.size(28.dp).clip(CONTROL_SHAPE).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, description, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A small button that stays on or off, for filters and view modes. */
@Composable
fun ToggleChip(text: String, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .height(26.dp)
            .clip(CircleShape)
            .background(if (selected) colors.primaryContainer else colors.surface)
            .border(1.dp, if (selected) colors.primary.copy(alpha = 0.5f) else colors.outlineVariant, CircleShape)
            .toggleable(selected, role = Role.Checkbox) { onClick() }
            .padding(horizontal = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

/** An on/off switch with its label. Clicking the label switches too. */
@Composable
fun LabeledSwitch(text: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier
            .clip(CONTROL_SHAPE)
            .toggleable(checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(width = 30.dp, height = 18.dp).background(if (checked) colors.primary else colors.outline, CircleShape)) {
            Box(Modifier.offset(x = if (checked) 14.dp else 2.dp, y = 2.dp).size(14.dp).background(Color.White, CircleShape))
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
    }
}

/** A single-line input field, as tall as the toolbar buttons beside it. */
@Composable
fun InputField(
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    val colors = MaterialTheme.colorScheme
    val interactions = remember { MutableInteractionSource() }
    val focused by interactions.collectIsFocusedAsState()
    val style = MaterialTheme.typography.bodyMedium
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = style.copy(color = colors.onSurface),
        cursorBrush = SolidColor(colors.primary),
        interactionSource = interactions,
        modifier = modifier,
        decorationBox = { field ->
            Row(
                Modifier
                    .height(CONTROL_HEIGHT)
                    .background(if (focused) colors.surface else colors.surfaceVariant, CONTROL_SHAPE)
                    .border(1.dp, if (focused) colors.primary else colors.outlineVariant, CONTROL_SHAPE)
                    .padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                icon?.let { Icon(it, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant) }
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) {
                        Text(placeholder, color = colors.onSurfaceVariant, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    field()
                }
            }
        },
    )
}

/** A short word on a tint of its own [color], such as a status code. */
@Composable
fun Badge(text: String, color: Color, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.background(color.copy(alpha = 0.1f), RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
        color = color,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** A failure and what to do about it. The text can be selected, to search for it or report it. */
@Composable
fun ProblemBanner(message: ProblemMessage, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = colors.errorContainer,
        contentColor = colors.onErrorContainer,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, colors.error.copy(alpha = 0.2f)),
    ) {
        SelectionContainer {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(message.cause, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                Text(message.action, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

/** What an area shows while it has no content: an icon and a sentence in the middle. */
@Composable
fun EmptyState(icon: ImageVector, text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Box(
                Modifier.size(48.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                text,
                Modifier.widthIn(max = 380.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** The arrow of a row that folds: right while folded, down while open. */
@Composable
fun FoldArrow(open: Boolean, modifier: Modifier = Modifier, size: Dp = 14.dp) {
    Box(modifier, contentAlignment = Alignment.Center) {
        Icon(
            if (open) HostIcons.ChevronDown else HostIcons.ChevronRight,
            null,
            Modifier.size(size),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** An entry of a list at the side, drawn as a rounded row that is filled while [selected]. */
@Composable
fun SideListRow(selected: Boolean, onClick: () -> Unit, indent: Dp = 0.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(start = 8.dp + indent, end = 8.dp, top = 1.dp, bottom = 1.dp)
            .clip(CONTROL_SHAPE)
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        content = content,
    )
}
