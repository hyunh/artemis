package hyunh.artemis.host.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import hyunh.artemis.core.DatabaseFile
import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.DatabaseProblem
import hyunh.artemis.core.DatabaseTable
import hyunh.artemis.core.SqlValue
import hyunh.artemis.core.TableColumn
import hyunh.artemis.host.storage.database.DatabaseActions
import hyunh.artemis.host.storage.database.DatabaseState
import hyunh.artemis.host.storage.database.DatabaseStore
import hyunh.artemis.host.storage.database.TableSelection

/** The database screen: the app's databases and tables on the left, the selected table's rows, and a row's values. */
@Composable
fun DatabaseScreen(state: DatabaseState, actions: DatabaseActions, panes: PaneWidths, modifier: Modifier = Modifier) {
    StorageScreen(
        header = state.header,
        onRefresh = actions::refresh,
        panes = panes,
        list = { DatabaseList(state, actions) },
        detail = { RowDetail(state) },
        modifier = modifier,
    ) {
        TableContent(state, actions)
    }
}

/** Databases, each followed by its tables and views; internal tables folded under their own entry. */
@Composable
private fun DatabaseList(state: DatabaseState, actions: DatabaseActions) {
    val strings = LocalStrings.current
    val databases = state.databases ?: return
    if (databases.isEmpty()) {
        Column {
            StorageNotice(strings.noDatabases)
            StorageNotice(strings.databasesFolderOnly)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize()) {
        databases.forEach { database ->
            item(key = "db:${database.name}") { DatabaseEntry(database) }
            val (internal, own) = database.tables.partition { it.internal }
            items(own, key = { "t:${database.name}:${it.name}" }) { table ->
                TableEntry(table, selected = state.selection == TableSelection(database.name, table.name)) {
                    actions.selectTable(database.name, table.name)
                }
            }
            if (internal.isNotEmpty()) {
                val shown = database.name in state.shownInternal
                item(key = "i:${database.name}") {
                    ListLine(
                        text = (if (shown) "▾ " else "▸ ") + strings.internalTables(internal.size),
                        muted = true,
                        onClick = { actions.toggleInternal(database.name) },
                    )
                }
                if (shown) {
                    items(internal, key = { "t:${database.name}:${it.name}" }) { table ->
                        TableEntry(table, selected = state.selection == TableSelection(database.name, table.name), indent = 2) {
                            actions.selectTable(database.name, table.name)
                        }
                    }
                }
            }
        }
        item(key = "folder") { StorageNotice(strings.databasesFolderOnly) }
    }
}

@Composable
private fun DatabaseEntry(database: DatabaseFile) {
    val strings = LocalStrings.current
    Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 4.dp)) {
        Text(database.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            "${byteText(database.sizeBytes)} · ${strings.engine(database.engine)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (database.problem != DatabaseProblem.None) {
            Text(
                strings.databaseProblem(database.problem, database.detail),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun TableEntry(table: DatabaseTable, selected: Boolean, indent: Int = 1, onClick: () -> Unit) {
    val strings = LocalStrings.current
    val kind = strings.tableKind(table.kind)
    Row(
        Modifier
            .fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(start = (12 * indent + 8).dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            table.name + (kind?.let { " ($it)" } ?: ""),
            Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            strings.rowCount(table.rowCount.takeIf { it != DatabaseTable.UNKNOWN_ROWS }),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun ListLine(text: String, muted: Boolean, onClick: () -> Unit) {
    Text(
        text,
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
        color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
        maxLines = 1,
    )
}

/** The selected table's columns and rows, with the range shown and buttons to move between pages. */
@Composable
private fun TableContent(state: DatabaseState, actions: DatabaseActions) {
    val strings = LocalStrings.current
    val selection = state.selection
    if (selection == null) {
        StorageNotice(strings.selectTable)
        return
    }
    val page = state.page
    val total = page?.totalRows ?: state.selectedTable?.rowCount?.takeIf { it != DatabaseTable.UNKNOWN_ROWS }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(selection.table, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (page != null && total != null) {
                Text(pageRangeText(strings, page), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.weight(1f))
            OutlinedButton(onClick = { actions.showPage(state.offset - DatabaseStore.PAGE_ROWS) }, enabled = page != null && state.offset > 0) {
                Text(strings.previousPage)
            }
            OutlinedButton(
                onClick = { actions.showPage(state.offset + DatabaseStore.PAGE_ROWS) },
                enabled = page != null && state.offset + page.rows.size < page.totalRows,
            ) {
                Text(strings.nextPage)
            }
        }
        if (page?.shortened == true) StorageNotice(strings.pageShortened, Modifier.padding(horizontal = 12.dp))
        HorizontalDivider()
        when {
            state.databases != null && state.selectedTable == null -> StorageNotice(strings.tableGone)
            page == null -> StorageNotice(strings.readingRows)
            page.rows.isEmpty() -> {
                PageTable(page, state.selectedRow, actions)
                StorageNotice(strings.noRows)
            }
            else -> PageTable(page, state.selectedRow, actions)
        }
    }
}

@Composable
private fun PageTable(page: DatabaseMessage.Page, selectedRow: Int?, actions: DatabaseActions) {
    val strings = LocalStrings.current
    val columns = listOf(TableColumn("#", 72.dp)) + page.columns.map { TableColumn(it.name, subtitle = columnSubtitle(it)) }
    DataTable(
        columns = columns,
        rowCount = page.rows.size,
        cell = { row, column ->
            if (column == 0) TableCell((page.offset + row + 1).toString(), muted = true) else cellText(strings, page.rows[row][column - 1])
        },
        modifier = Modifier.fillMaxSize(),
        selectedRow = selectedRow,
        onSelectRow = { actions.selectRow(it.takeIf { index -> index != selectedRow }) },
    )
}

/** Every value of the selected row, with its column and how SQLite stored it. */
@Composable
private fun RowDetail(state: DatabaseState) {
    val strings = LocalStrings.current
    val page = state.page
    val index = state.selectedRow
    val row = if (page != null && index != null) page.rows.getOrNull(index) else null
    if (page == null || index == null || row == null) {
        DetailPlaceholder(strings.noRowSelected)
        return
    }
    SelectionContainer {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(strings.rowTitle(page.offset + index + 1), style = MaterialTheme.typography.titleMedium)
            page.columns.zip(row).forEach { (column, value) ->
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(column.name, fontWeight = FontWeight.SemiBold)
                    Text(
                        valueSummary(strings, column, value),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val full = fullValue(strings, value)
                    Text(
                        full.text,
                        fontFamily = if (value is SqlValue.Blob) FontFamily.Monospace else FontFamily.Default,
                        fontStyle = if (full.muted) FontStyle.Italic else FontStyle.Normal,
                        color = if (full.muted) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
                    )
                }
            }
        }
    }
}

/** "Rows 101–200 of 1,000,000", or nothing past the end. */
internal fun pageRangeText(strings: Strings, page: DatabaseMessage.Page): String =
    if (page.rows.isEmpty()) strings.rowCount(page.totalRows)
    else strings.pageRange(page.offset + 1, page.offset + page.rows.size, page.totalRows)

/** The declared type, NOT NULL and primary key position of a column, as in `INTEGER · NOT NULL · PK`. */
internal fun columnSubtitle(column: TableColumn): String = listOfNotNull(
    column.declaredType.ifEmpty { null },
    "NOT NULL".takeIf { column.notNull },
    when (column.primaryKey) {
        0 -> null
        1 -> "PK"
        else -> "PK ${column.primaryKey}"
    },
).joinToString(" · ")

internal fun SqlValue.storedType(): StoredType = when (this) {
    SqlValue.Null -> StoredType.Null
    is SqlValue.Integer -> StoredType.Integer
    is SqlValue.Real -> StoredType.Real
    is SqlValue.Text -> StoredType.Text
    is SqlValue.Blob -> StoredType.Blob
}

/**
 * One value on a single line of the table. NULL and empty text are dimmed words, so they stay apart from each other
 * and from text that reads "NULL"; a BLOB shows its first bytes in hexadecimal and its size.
 */
internal fun cellText(strings: Strings, value: SqlValue): TableCell = when (value) {
    SqlValue.Null -> TableCell(strings.nullValue, muted = true)
    is SqlValue.Integer -> TableCell(value.value.toString())
    is SqlValue.Real -> TableCell(value.value.toString())
    is SqlValue.Text ->
        if (value.value.isEmpty() && value.length == 0L) TableCell(strings.emptyText, muted = true)
        else TableCell(value.value.replace("\r\n", " ⏎ ").replace('\n', '⏎').let { if (value.truncated) "$it…" else it })
    is SqlValue.Blob -> TableCell(
        value.bytes.take(CELL_BLOB_BYTES).joinToString("", prefix = "x'", postfix = if (value.length > CELL_BLOB_BYTES) "…'" else "'") {
            "%02x".format(it)
        } + " · " + byteText(value.length),
    )
}

private const val CELL_BLOB_BYTES = 8

/** The line under a column's name in the details: declared type, how the value was stored, and its size. */
internal fun valueSummary(strings: Strings, column: TableColumn, value: SqlValue): String = listOfNotNull(
    columnSubtitle(column).ifEmpty { null },
    strings.storedType(value.storedType()),
    when (value) {
        is SqlValue.Text -> strings.characters(value.length)
        is SqlValue.Blob -> byteText(value.length)
        else -> null
    },
).joinToString(" · ")

/** A value in full, as far as it was read: text with a note when cut, a BLOB in hexadecimal. */
internal fun fullValue(strings: Strings, value: SqlValue): TableCell = when (value) {
    SqlValue.Null -> TableCell(strings.nullValue, muted = true)
    is SqlValue.Integer -> TableCell(value.value.toString())
    is SqlValue.Real -> TableCell(value.value.toString())
    is SqlValue.Text -> when {
        value.length == 0L -> TableCell(strings.emptyText, muted = true)
        value.truncated -> TableCell(value.value + "\n\n" + strings.textTruncated(value.value.codePointCount(0, value.value.length).toLong(), value.length))
        else -> TableCell(value.value)
    }
    is SqlValue.Blob -> if (value.length == 0L) TableCell("x''", muted = true) else TableCell(strings.hexText(value.bytes, value.length))
}
