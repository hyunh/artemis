package hyunh.artemis.host.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import hyunh.artemis.host.storage.StorageHeader
import hyunh.artemis.host.storage.StorageStatus
import java.awt.Cursor

/**
 * The frame every storage screen uses: the refresh bar on top, then the list of stores on the left, the selected
 * store's content in the middle, and the details of what is selected on the right.
 */
@Composable
fun StorageScreen(
    header: StorageHeader,
    onRefresh: () -> Unit,
    panes: PaneWidths,
    list: @Composable () -> Unit,
    detail: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    DetailSplit(panes, modifier, detail = detail) {
        Column(Modifier.fillMaxSize()) {
            StorageBar(header, onRefresh)
            HorizontalDivider()
            SplitRow(
                side = PanelSide.Start,
                width = { panes.storageList },
                onWidthChange = { panes.storageList = it },
                limits = STORAGE_LIST_LIMITS,
                panel = list,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                content = content,
            )
        }
    }
}

/** The refresh button, what is happening, and why the last read failed. */
@Composable
private fun StorageBar(header: StorageHeader, onRefresh: () -> Unit) {
    val strings = LocalStrings.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            ToolButton(strings.refresh, onRefresh, icon = HostIcons.Refresh, enabled = header.status !is StorageStatus.Reading)
            strings.storageStatusText(header)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        val status = header.status
        if (status is StorageStatus.Failed) ProblemBanner(strings.storageFailure(status.failure))
    }
}

/** A message shown in place of content, such as why a store cannot be read. */
@Composable
fun StorageNotice(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier.padding(horizontal = 16.dp, vertical = 12.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** A column of [DataTable]. */
data class TableColumn(val title: String, val width: Dp = 160.dp, val subtitle: String? = null)

/**
 * One cell of [DataTable], already shortened for a single line.
 *
 * @property muted drawn dimmed and in italics, for values that are not data as such (NULL, "truncated")
 */
data class TableCell(val text: String, val muted: Boolean = false)

/**
 * A table of [rowCount] rows by [columns], drawing only the rows in view. Columns can be widened by dragging the border
 * on their right in the header, and the table scrolls sideways when it is wider than the screen. Each cell is one line.
 *
 * @param cell the cell at a row and column index
 * @param selectedRow the row drawn as selected, if any
 */
@Composable
fun DataTable(
    columns: List<TableColumn>,
    rowCount: Int,
    cell: (row: Int, column: Int) -> TableCell,
    modifier: Modifier = Modifier,
    selectedRow: Int? = null,
    onSelectRow: (Int) -> Unit = {},
) {
    // Widths the user set by dragging; reset when the columns change.
    val widths = remember(columns) { mutableStateListOf<Dp>().apply { addAll(columns.map { it.width }) } }
    val horizontal = rememberScrollState()
    Column(modifier.horizontalScroll(horizontal)) {
        Row(Modifier.height(IntrinsicSize.Min).background(MaterialTheme.colorScheme.surfaceVariant)) {
            columns.forEachIndexed { index, column ->
                Column(Modifier.width(widths[index]).padding(horizontal = 12.dp, vertical = 7.dp)) {
                    Text(column.title, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    column.subtitle?.let {
                        Text(
                            it,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                ColumnResizeHandle { delta -> widths[index] = (widths[index] + delta).coerceAtLeast(MIN_COLUMN_WIDTH) }
            }
        }
        val tableWidth = widths.fold(0.dp) { sum, width -> sum + width + HANDLE_WIDTH }
        HorizontalDivider(Modifier.width(tableWidth))
        LazyColumn(Modifier.fillMaxHeight()) {
            items((0 until rowCount).toList(), key = { it }) { row ->
                val selected = row == selectedRow
                Row(
                    Modifier
                        .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                        .clickable { onSelectRow(row) }
                        .height(TABLE_ROW_HEIGHT),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    columns.indices.forEach { column ->
                        val value = cell(row, column)
                        Text(
                            value.text,
                            Modifier.width(widths[column] + HANDLE_WIDTH).padding(horizontal = 12.dp),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontStyle = if (value.muted) FontStyle.Italic else FontStyle.Normal,
                            color = if (value.muted) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
                        )
                    }
                }
                HorizontalDivider(Modifier.width(tableWidth), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            }
        }
    }
}

private val TABLE_ROW_HEIGHT = 30.dp
private val MIN_COLUMN_WIDTH = 48.dp
private val HANDLE_WIDTH = 5.dp

/** The border on a header cell's right, dragged sideways to resize the column. */
@Composable
private fun ColumnResizeHandle(onDrag: (Dp) -> Unit) {
    val density = LocalDensity.current
    val currentOnDrag by rememberUpdatedState(onDrag)
    val state = rememberDraggableState { px -> currentOnDrag(with(density) { px.toDp() }) }
    Box(
        Modifier
            .width(HANDLE_WIDTH)
            .fillMaxHeight()
            .pointerHoverIcon(remember { PointerIcon(Cursor(Cursor.E_RESIZE_CURSOR)) })
            .draggable(state, Orientation.Horizontal),
    ) {
        VerticalDivider(Modifier.align(Alignment.Center))
    }
}
