package hyunh.artemis.host.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import hyunh.artemis.core.PreferencesFileInfo
import hyunh.artemis.core.PreferencesKind
import hyunh.artemis.core.PreferencesLimits
import hyunh.artemis.host.storage.StorageStatus
import hyunh.artemis.host.storage.preferences.KeyValueEntry
import hyunh.artemis.host.storage.preferences.PreferencesActions
import hyunh.artemis.host.storage.preferences.PreferencesContent
import hyunh.artemis.host.storage.preferences.PreferencesState
import hyunh.artemis.host.storage.preferences.ProtoRow
import hyunh.artemis.host.storage.preferences.StoreRef
import hyunh.artemis.host.storage.preferences.StoredValue

/**
 * The preferences screen: the app's DataStore and SharedPreferences files on the left, the selected file's keys and
 * values, and a value in full.
 */
@Composable
fun PreferencesScreen(state: PreferencesState, actions: PreferencesActions, panes: PaneWidths, modifier: Modifier = Modifier) {
    StorageScreen(
        header = state.header,
        onRefresh = actions::refresh,
        panes = panes,
        list = { StoreList(state, actions::select) },
        detail = { ItemDetail(state) },
        modifier = modifier,
    ) {
        StoreContent(state, actions::selectItem)
    }
}

/** The stores in two groups: DataStore (Preferences and Proto) and SharedPreferences. */
@Composable
private fun StoreList(state: PreferencesState, onSelect: (StoreRef) -> Unit) {
    val strings = LocalStrings.current
    val files = state.files
    when {
        files == null -> if (state.header.status !is StorageStatus.Reading) StorageNotice(strings.noPreferenceFiles)
        files.isEmpty() -> StorageNotice(strings.noPreferenceFiles)
        else -> {
            val (shared, dataStores) = files.partition { it.kind == PreferencesKind.SharedPreferences }
            val listState = rememberLazyListState()
            Box(Modifier.fillMaxSize()) {
                LazyColumn(Modifier.fillMaxSize(), listState) {
                    for ((title, group) in listOf("DataStore" to dataStores, "SharedPreferences" to shared)) {
                        item(key = title) { GroupTitle(title) }
                        if (group.isEmpty()) item(key = "$title-none") { GroupEmpty(strings.noStoresInGroup) }
                        items(group, key = { "${it.kind}/${it.name}" }) { file ->
                            val ref = StoreRef(file.kind, file.name)
                            StoreItem(file, selected = ref == state.selected, onClick = { onSelect(ref) })
                        }
                    }
                }
                VerticalScrollbar(rememberScrollbarAdapter(listState), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
            }
        }
    }
}

@Composable
private fun GroupTitle(text: String) {
    Text(
        text,
        Modifier.padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 6.dp),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun GroupEmpty(text: String) {
    Text(
        text,
        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun StoreItem(file: PreferencesFileInfo, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    SideListRow(selected, onClick) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(HostIcons.File, null, Modifier.size(16.dp), tint = if (selected) colors.primary else colors.onSurfaceVariant)
            Column {
                Text(
                    file.name,
                    color = if (selected) colors.onSecondaryContainer else colors.onSurface,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val size = byteText(file.sizeBytes)
                Text(
                    if (file.kind == PreferencesKind.SharedPreferences) size else "${preferencesKindLabel(file.kind)} · $size",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

/** The selected store's keys and values, or its fields for a Proto DataStore. */
@Composable
private fun StoreContent(state: PreferencesState, onSelectItem: (String?) -> Unit) {
    val strings = LocalStrings.current
    val content = state.content
    when {
        state.selected == null -> if (!state.files.isNullOrEmpty()) EmptyState(HostIcons.File, strings.selectPreferenceFile)
        content == null -> StorageNotice(if (state.header.status is StorageStatus.Reading) strings.reading else strings.storeNotRead)
        else -> when (content) {
            is PreferencesContent.Entries -> EntryTable(content, state.selectedItem, onSelectItem)
            is PreferencesContent.ProtoFields -> ProtoTable(content, state.selectedItem, onSelectItem)
            is PreferencesContent.TooLarge ->
                StorageNotice(strings.tooLarge(byteText(content.sizeBytes), byteText(PreferencesLimits.DATA_STORE_FILE_BYTES.toLong())))
            is PreferencesContent.Unreadable -> StorageNotice(strings.unreadable(content.ref.kind, byteText(content.sizeBytes)))
        }
    }
}

@Composable
private fun EntryTable(content: PreferencesContent.Entries, selectedKey: String?, onSelect: (String?) -> Unit) {
    val strings = LocalStrings.current
    val entries = content.entries
    Column(Modifier.fillMaxSize()) {
        if (content.totalEntries > entries.size) StorageNotice(strings.keysCut(entries.size, content.totalEntries))
        if (entries.isEmpty()) {
            if (content.totalEntries == 0) StorageNotice(strings.noKeys)
            return@Column
        }
        val columns = remember(strings) {
            listOf(TableColumn(strings.keyColumn, 220.dp), TableColumn(strings.typeColumn, 150.dp), TableColumn(strings.valueColumn, 420.dp))
        }
        DataTable(
            columns = columns,
            rowCount = entries.size,
            cell = { row, column -> entryCell(strings, entries[row], column) },
            selectedRow = entries.indexOfFirst { it.key == selectedKey }.takeIf { it >= 0 },
            onSelectRow = { onSelect(entries[it].key) },
        )
    }
}

private fun entryCell(strings: Strings, entry: KeyValueEntry, column: Int): TableCell = when (column) {
    0 -> TableCell(entry.key)
    1 -> TableCell(strings.typeName(entry.value))
    else -> when (val value = entry.value) {
        // An empty string is shown dimmed as quotes, so it does not look like a missing value.
        is StoredValue.Text -> if (value.value.isEmpty()) TableCell("\"\"", muted = true) else TableCell(cellText(value))
        is StoredValue.Unknown -> TableCell("—", muted = true)
        else -> TableCell(cellText(value))
    }
}

@Composable
private fun ProtoTable(content: PreferencesContent.ProtoFields, selectedId: String?, onSelect: (String?) -> Unit) {
    val strings = LocalStrings.current
    val rows = content.rows
    Column(Modifier.fillMaxSize()) {
        StorageNotice(strings.protoNote)
        if (content.truncated) StorageNotice(strings.fieldsCut(rows.size))
        if (rows.isEmpty()) {
            StorageNotice(strings.noFields)
            return@Column
        }
        val columns = remember(strings) {
            listOf(
                TableColumn(strings.fieldColumn, 140.dp),
                TableColumn(strings.wireTypeColumn, 130.dp),
                TableColumn(strings.valueColumn, 300.dp),
                TableColumn(strings.otherReadingsColumn, 320.dp),
            )
        }
        DataTable(
            columns = columns,
            rowCount = rows.size,
            cell = { row, column -> protoCell(strings, rows[row], column) },
            selectedRow = rows.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 },
            onSelectRow = { onSelect(rows[it].id) },
        )
    }
}

private fun protoCell(strings: Strings, row: ProtoRow, column: Int): TableCell = when (column) {
    // Indented by depth, so nested fields read as a tree.
    0 -> TableCell("  ".repeat(row.depth) + row.path)
    1 -> TableCell(wireTypeName(row.wireType))
    2 -> TableCell(strings.readingText(row.readings.first(), withType = false))
    else -> TableCell(row.readings.drop(1).joinToString(" · ") { strings.readingText(it, withType = true) }, muted = true)
}

/** The selected key's value in full, or the selected field's readings. */
@Composable
private fun ItemDetail(state: PreferencesState) {
    val strings = LocalStrings.current
    val id = state.selectedItem
    val content = state.content
    // Switching items resets the scroll position.
    key(state.selected, id) {
        when {
            id == null -> DetailPlaceholder(strings.noKeySelected)
            content is PreferencesContent.Entries ->
                content.entries.firstOrNull { it.key == id }?.let { EntryDetail(it) } ?: DetailPlaceholder(strings.noKeySelected)
            content is PreferencesContent.ProtoFields ->
                content.rows.firstOrNull { it.id == id }?.let { ProtoDetail(it) } ?: DetailPlaceholder(strings.noKeySelected)
            else -> DetailPlaceholder(strings.noKeySelected)
        }
    }
}

@Composable
private fun EntryDetail(entry: KeyValueEntry) {
    val strings = LocalStrings.current
    val value = entry.value
    val notes = buildList {
        when (value) {
            is StoredValue.Text -> value.originalBytes?.let {
                add(strings.truncated(byteText(it), byteText(PreferencesLimits.VALUE_BYTES.toLong())))
            }
            is StoredValue.TextSet -> {
                value.originalItems?.let { add(strings.itemsCut(value.items.size, it)) }
                value.originalBytes?.let { add(strings.truncated(byteText(it), byteText(PreferencesLimits.VALUE_BYTES.toLong()))) }
            }
            else -> Unit
        }
    }
    val text = when (value) {
        is StoredValue.Text -> value.value
        is StoredValue.TextSet -> value.items.joinToString("\n")
        // The hexadecimal view says itself when the bytes are only the beginning.
        is StoredValue.Bytes -> strings.hexText(value.bytes, value.originalSize)
        is StoredValue.Unknown -> ""
        else -> cellText(value)
    }
    DetailBody(title = entry.key, subtitle = strings.typeName(value), notes = notes, text = text)
}

@Composable
private fun ProtoDetail(row: ProtoRow) {
    val strings = LocalStrings.current
    val readings = row.readings.joinToString("\n") { strings.readingText(it, withType = true) }
    val text = row.bytes?.let { readings + "\n\n" + strings.hexText(it.bytes, it.originalSize) } ?: readings
    DetailBody(title = "${strings.fieldColumn} ${row.path}", subtitle = wireTypeName(row.wireType), notes = emptyList(), text = text)
}

@Composable
private fun DetailBody(title: String, subtitle: String, notes: List<String>, text: String) {
    val scroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
        SelectionContainer {
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                notes.forEach {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    text,
                    Modifier
                        .padding(top = 6.dp)
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant, CONTROL_SHAPE)
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}
