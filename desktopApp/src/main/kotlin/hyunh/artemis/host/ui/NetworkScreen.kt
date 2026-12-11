package hyunh.artemis.host.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import hyunh.artemis.host.network.NetworkEntry
import hyunh.artemis.host.network.NetworkFilter
import hyunh.artemis.host.network.Outcome
import hyunh.artemis.host.network.StatusGroup
import hyunh.artemis.host.network.methodOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.withContext

private val TIME_WIDTH = 96.dp
private val METHOD_WIDTH = 68.dp
private val STATUS_WIDTH = 52.dp
private val DURATION_WIDTH = 72.dp
private val SIZE_WIDTH = 72.dp

private class FilteredList(val entries: List<NetworkEntry>, val methods: List<String>)

/** Filter bar and request list in the middle, and the details of the selected request on the right. */
@Composable
fun NetworkScreen(entries: List<NetworkEntry>, onClear: () -> Unit, modifier: Modifier = Modifier, panes: PaneWidths = remember { PaneWidths() }) {
    val strings = LocalStrings.current
    var filter by remember { mutableStateOf(NetworkFilter()) }
    var selectedKey by remember { mutableStateOf<Long?>(null) }

    // Filter off the UI thread so the screen does not freeze with many rows. Cancelling on every new list would mean no
    // result ever comes out when filtering is slow, so finish the current run and then process the latest list.
    val latest by rememberUpdatedState(entries)
    val filtered by produceState(FilteredList(entries, emptyList()), filter) {
        snapshotFlow { latest }.conflate().collect { current ->
            value = withContext(Dispatchers.Default) {
                FilteredList(filter.apply(current), methodOptions(current, filter.methods))
            }
        }
    }
    // The list is ordered by sequence number, so binary search it. Close the details if the row was dropped or cleared.
    val selected = selectedKey?.let { key ->
        entries.getOrNull(entries.binarySearchBy(key) { it.key })
    }

    DetailSplit(
        panes = panes,
        modifier = modifier,
        detail = {
            if (selected != null) {
                RequestDetail(selected, onClose = { selectedKey = null }, Modifier.fillMaxSize())
            } else {
                DetailPlaceholder(strings.noRequestSelected)
            }
        },
    ) {
        Column(Modifier.fillMaxSize()) {
            FilterBar(filter, filtered.methods, strings.count(filtered.entries.size, entries.size, filter.isActive), { filter = it }, onClear)
            HorizontalDivider()
            RequestList(
                entries = filtered.entries,
                selectedKey = selected?.key,
                emptyText = if (entries.isEmpty()) strings.noRequests else strings.noMatchingRequests,
                onSelect = { selectedKey = it },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun FilterBar(
    filter: NetworkFilter,
    methods: List<String>,
    count: String,
    onChange: (NetworkFilter) -> Unit,
    onClear: () -> Unit,
) {
    val strings = LocalStrings.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InputField(filter.url, strings.searchUrl, { onChange(filter.copy(url = it)) }, Modifier.weight(1f))
            InputField(
                value = filter.statusCode,
                placeholder = strings.statusCode,
                onValueChange = { text -> onChange(filter.copy(statusCode = text.filter(Char::isDigit).take(3))) },
                modifier = Modifier.width(120.dp),
            )
            MethodMenu(methods, filter.methods) { onChange(filter.copy(methods = it)) }
            OutlinedButton(onClick = onClear) { Text(strings.clear) }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusGroup.entries.forEach { group ->
                val on = group in filter.statuses
                FilterChip(
                    selected = on,
                    onClick = { onChange(filter.copy(statuses = if (on) filter.statuses - group else filter.statuses + group)) },
                    label = { Text(strings.statusGroup(group)) },
                )
            }
            if (filter.isActive) TextButton(onClick = { onChange(NetworkFilter()) }) { Text(strings.clearFilters) }
            Text(
                count,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.End,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/**
 * A single-line input field drawn with foundation's [BasicTextField]. Originally material3 and foundation versions did
 * not match and Material's TextField crashed when drawn; with the versions aligned, Material's TextField can now be
 * drawn too (the rendering test checks this). This field just predates that.
 */
@Composable
private fun InputField(value: String, placeholder: String, onValueChange: (String) -> Unit, modifier: Modifier) {
    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        modifier = modifier,
        decorationBox = { field ->
            Box(
                Modifier
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(8.dp))
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            ) {
                if (value.isEmpty()) {
                    Text(placeholder, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                }
                field()
            }
        },
    )
}

@Composable
private fun MethodMenu(methods: List<String>, selected: Set<String>, onChange: (Set<String>) -> Unit) {
    val strings = LocalStrings.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = methods.isNotEmpty()) {
            val label = if (selected.isEmpty()) strings.allMethods else selected.sorted().joinToString(", ")
            Text("${strings.methods(label)} ▾", maxLines = 1)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            methods.forEach { method ->
                val on = method in selected
                DropdownMenuItem(
                    text = { Text(method) },
                    leadingIcon = { Text(if (on) "✓" else "") },
                    onClick = { onChange(if (on) selected - method else selected + method) },
                )
            }
        }
    }
}

@Composable
private fun RequestList(
    entries: List<NetworkEntry>,
    selectedKey: Long?,
    emptyText: String,
    onSelect: (Long) -> Unit,
    modifier: Modifier,
) {
    val listState = rememberLazyListState()
    // Must be read before laying out the new list to know whether the previous frame was at the bottom.
    val wasAtBottom = remember(entries) { Snapshot.withoutReadObservation { !listState.canScrollForward } }
    LaunchedEffect(entries) {
        // Only request it for the next layout. scrollToItem may throw if called during layout.
        if (wasAtBottom && entries.isNotEmpty()) listState.requestScrollToItem(entries.lastIndex)
    }

    val strings = LocalStrings.current
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            HeaderCell(strings.time, TIME_WIDTH)
            HeaderCell(strings.method, METHOD_WIDTH)
            Text(strings.url, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
            HeaderCell(strings.status, STATUS_WIDTH)
            HeaderCell(strings.duration, DURATION_WIDTH, TextAlign.End)
            HeaderCell(strings.size, SIZE_WIDTH, TextAlign.End)
        }
        HorizontalDivider()
        if (entries.isEmpty()) {
            Text(emptyText, Modifier.padding(12.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            Box(Modifier.fillMaxSize()) {
                LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    items(entries, key = { it.key }) { entry ->
                        RequestRow(entry, entry.key == selectedKey) { onSelect(entry.key) }
                    }
                }
                VerticalScrollbar(
                    adapter = rememberScrollbarAdapter(listState),
                    modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
                )
            }
        }
    }
}

@Composable
private fun HeaderCell(text: String, width: Dp, align: TextAlign = TextAlign.Start) {
    Text(text, Modifier.width(width), textAlign = align, style = MaterialTheme.typography.labelMedium, maxLines = 1)
}

@Composable
private fun RequestRow(entry: NetworkEntry, selected: Boolean, onClick: () -> Unit) {
    val strings = LocalStrings.current
    val summary = remember(entry, strings) { entry.summary(strings) }
    val background = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    Row(
        Modifier.fillMaxWidth().background(background).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Cell(summary.time, TIME_WIDTH)
        Cell(summary.method, METHOD_WIDTH, weight = FontWeight.SemiBold)
        Text(
            summary.url,
            Modifier.weight(1f).padding(end = 8.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium,
        )
        Cell(summary.status, STATUS_WIDTH, color = statusColor(entry.outcome), weight = FontWeight.SemiBold)
        Cell(summary.duration, DURATION_WIDTH, align = TextAlign.End)
        Cell(summary.size, SIZE_WIDTH, align = TextAlign.End)
    }
}

@Composable
private fun Cell(
    text: String,
    width: Dp,
    align: TextAlign = TextAlign.Start,
    color: Color = Color.Unspecified,
    weight: FontWeight? = null,
) {
    Text(
        text,
        Modifier.width(width),
        textAlign = align,
        color = color,
        fontWeight = weight,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodyMedium,
    )
}

fun statusColor(outcome: Outcome): Color = when (outcome) {
    Outcome.Pending, Outcome.Interrupted -> Color(0xFF757575)
    is Outcome.Failed -> Color(0xFFC62828)
    is Outcome.Completed -> when (outcome.statusCode) {
        in 200..299 -> Color(0xFF2E7D32)
        in 300..399 -> Color(0xFF1565C0)
        in 400..499 -> Color(0xFFE65100)
        in 500..599 -> Color(0xFFC62828)
        else -> Color.Unspecified
    }
}
