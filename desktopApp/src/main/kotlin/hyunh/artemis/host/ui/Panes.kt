package hyunh.artemis.host.ui

import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import java.awt.Cursor

/** The width limits of a resizable panel, and how much room it must leave for the content beside it. */
data class PanelLimits(val default: Dp, val min: Dp, val max: Dp, val minRest: Dp)

/** The left menu: connection info and the feature list. */
val SIDEBAR_LIMITS = PanelLimits(default = 256.dp, min = 190.dp, max = 400.dp, minRest = 560.dp)

/** The right panel showing the details of what is selected in the main screen. */
val DETAIL_LIMITS = PanelLimits(default = 400.dp, min = 260.dp, max = 1000.dp, minRest = 300.dp)

/** The list of stores on the left of a storage screen. */
val STORAGE_LIST_LIMITS = PanelLimits(default = 280.dp, min = 180.dp, max = 600.dp, minRest = 300.dp)

/** The layout tree beside the screenshot in the main screen. */
val TREE_LIMITS = PanelLimits(default = 320.dp, min = 200.dp, max = 800.dp, minRest = 160.dp)

/**
 * The width a panel is drawn at when [requested] and [available] is the width of the whole row. Leaves [PanelLimits.minRest]
 * for the content beside it, but never goes below [PanelLimits.min] even if the row is too narrow for both.
 */
fun PanelLimits.fit(requested: Dp, available: Dp): Dp =
    minOf(requested, max, available - minRest).coerceAtLeast(min)

/** The panel widths the user set by dragging. Kept while the Host runs so switching features keeps them. */
@Stable
class PaneWidths {
    var sidebar by mutableStateOf(SIDEBAR_LIMITS.default)
    var detail by mutableStateOf(DETAIL_LIMITS.default)
    var tree by mutableStateOf(TREE_LIMITS.default)
    var storageList by mutableStateOf(STORAGE_LIST_LIMITS.default)
}

enum class PanelSide { Start, End }

/**
 * A row of a panel on [side] and [content] filling the rest, split by a border the user can drag to resize the panel.
 * The width is stored in the caller: [width] reads it and [onWidthChange] writes it. It is read through a function so
 * that drag events arriving before the next recomposition still add up.
 */
@Composable
fun SplitRow(
    side: PanelSide,
    width: () -> Dp,
    onWidthChange: (Dp) -> Unit,
    limits: PanelLimits,
    panel: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(modifier) {
        val fitted = limits.fit(width(), maxWidth)
        val resize = { delta: Dp -> onWidthChange(limits.fit(limits.fit(width(), maxWidth) + delta, maxWidth)) }
        Row(Modifier.fillMaxSize()) {
            if (side == PanelSide.Start) {
                Box(Modifier.width(fitted).fillMaxHeight()) { panel() }
                ResizeHandle(resize)
                Box(Modifier.weight(1f).fillMaxHeight()) { content() }
            } else {
                Box(Modifier.weight(1f).fillMaxHeight()) { content() }
                // Dragging to the left widens a panel on the end side.
                ResizeHandle { delta -> resize(-delta) }
                Box(Modifier.width(fitted).fillMaxHeight()) { panel() }
            }
        }
    }
}

/** The main screen of a feature with the details panel on its right. */
@Composable
fun DetailSplit(panes: PaneWidths, modifier: Modifier = Modifier, detail: @Composable () -> Unit, content: @Composable () -> Unit) {
    SplitRow(PanelSide.End, { panes.detail }, { panes.detail = it }, DETAIL_LIMITS, detail, modifier, content)
}

/** What the details panel shows while nothing is selected. */
@Composable
fun DetailPlaceholder(text: String) {
    EmptyState(HostIcons.Pointer, text)
}

/** A divider line with a wider area around it that can be dragged sideways. Reports the drag distance. */
@Composable
private fun ResizeHandle(onDrag: (Dp) -> Unit) {
    val density = LocalDensity.current
    val currentOnDrag by rememberUpdatedState(onDrag)
    val state = rememberDraggableState { px -> currentOnDrag(with(density) { px.toDp() }) }
    val interactions = remember { MutableInteractionSource() }
    val hovered by interactions.collectIsHoveredAsState()
    val dragged by interactions.collectIsDraggedAsState()
    val active = hovered || dragged
    // Drawn over the panels on both sides, so the line has no gap beside it while the area to grab stays wide.
    Box(Modifier.width(1.dp).fillMaxHeight().zIndex(1f)) {
        Box(
            Modifier
                .requiredWidth(HANDLE_GRAB_WIDTH)
                .fillMaxHeight()
                .pointerHoverIcon(remember { PointerIcon(Cursor(Cursor.E_RESIZE_CURSOR)) })
                .hoverable(interactions)
                .draggable(state, Orientation.Horizontal, interactionSource = interactions),
        ) {
            VerticalDivider(
                Modifier.align(Alignment.Center),
                thickness = if (active) 2.dp else 1.dp,
                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
            )
        }
    }
}

private val HANDLE_GRAB_WIDTH = 7.dp
