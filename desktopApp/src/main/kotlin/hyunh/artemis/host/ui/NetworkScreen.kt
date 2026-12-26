package hyunh.artemis.host.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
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

private val TIME_WIDTH = 100.dp
private val METHOD_WIDTH = 68.dp
private val STATUS_WIDTH = 72.dp
private val DURATION_WIDTH = 72.dp
private val SIZE_WIDTH = 72.dp
private val ROW_HEIGHT = 32.dp

private val SEARCH_BESIDE_MIN_WIDTH = 520.dp

/** Which columns the request list has room for. The URL, method and status always show; the rest are in the details too. */
private class ListColumns(width: Dp) {
    val time = width >= 600.dp
    val size = width >= 500.dp
    val duration = width >= 420.dp

    /** Whether URLs show their host. It is often the same for every request, so the path gets the little room there is. */
    val host = width >= 420.dp
}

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
                emptyIcon = if (entries.isEmpty()) HostIcons.Network else HostIcons.Search,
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
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val search: @Composable (Modifier) -> Unit = {
            InputField(filter.url, strings.searchUrl, { url -> onChange(filter.copy(url = url)) }, it, HostIcons.Search)
        }
        BoxWithConstraints {
            // The search field gets a line of its own where the controls beside it would leave it no room.
            val oneLine = maxWidth >= SEARCH_BESIDE_MIN_WIDTH
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!oneLine) search(Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (oneLine) search(Modifier.weight(1f))
                    InputField(
                        value = filter.statusCode,
                        placeholder = strings.statusCode,
                        onValueChange = { text -> onChange(filter.copy(statusCode = text.filter(Char::isDigit).take(3))) },
                        modifier = if (oneLine) Modifier.width(110.dp) else Modifier.weight(1f),
                    )
                    MethodMenu(methods, filter.methods) { onChange(filter.copy(methods = it)) }
                    if (oneLine) {
                        ToolButton(strings.clear, onClear, icon = HostIcons.Clear)
                    } else {
                        IconAction(HostIcons.Clear, strings.clear, onClear)
                    }
                }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Wraps in a narrow window, so the last filters stay reachable.
            FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                StatusGroup.entries.forEach { group ->
                    val on = group in filter.statuses
                    ToggleChip(strings.statusGroup(group), on, onClick = {
                        onChange(filter.copy(statuses = if (on) filter.statuses - group else filter.statuses + group))
                    })
                }
                if (filter.isActive) {
                    Text(
                        strings.clearFilters,
                        Modifier
                            .clip(CONTROL_SHAPE)
                            .clickable(role = Role.Button) { onChange(NetworkFilter()) }
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Text(
                count,
                Modifier.padding(start = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun MethodMenu(methods: List<String>, selected: Set<String>, onChange: (Set<String>) -> Unit) {
    val strings = LocalStrings.current
    var expanded by remember { mutableStateOf(false) }
    Box {
        val label = if (selected.isEmpty()) strings.allMethods else selected.sorted().joinToString(", ")
        ToolButton(
            strings.methods(label),
            onClick = { expanded = true },
            modifier = Modifier.widthIn(max = 220.dp),
            trailingIcon = HostIcons.ChevronDown,
            enabled = methods.isNotEmpty(),
        )
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, shape = RoundedCornerShape(10.dp)) {
            methods.forEach { method ->
                val on = method in selected
                DropdownMenuItem(
                    modifier = Modifier.height(MENU_ITEM_HEIGHT),
                    text = { Text(method, style = MaterialTheme.typography.labelLarge, color = methodColor(method)) },
                    leadingIcon = { if (on) Icon(HostIcons.Check, null, Modifier.size(16.dp)) },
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
    emptyIcon: ImageVector,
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
    BoxWithConstraints(modifier) {
        val columns = remember(maxWidth) { ListColumns(maxWidth) }
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(HEADER_HEIGHT)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (columns.time) HeaderCell(strings.time, Modifier.width(TIME_WIDTH))
                HeaderCell(strings.method, Modifier.width(METHOD_WIDTH))
                HeaderCell(strings.url, Modifier.weight(1f))
                HeaderCell(strings.status, Modifier.width(STATUS_WIDTH))
                if (columns.duration) HeaderCell(strings.duration, Modifier.width(DURATION_WIDTH), TextAlign.End)
                if (columns.size) HeaderCell(strings.size, Modifier.width(SIZE_WIDTH), TextAlign.End)
            }
            HorizontalDivider()
            if (entries.isEmpty()) {
                EmptyState(emptyIcon, emptyText)
            } else {
                Box(Modifier.fillMaxSize()) {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                        items(entries, key = { it.key }) { entry ->
                            RequestRow(entry, columns, entry.key == selectedKey) { onSelect(entry.key) }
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
}

@Composable
private fun HeaderCell(text: String, modifier: Modifier, align: TextAlign = TextAlign.Start) {
    Text(
        text,
        modifier,
        textAlign = align,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
    )
}

@Composable
private fun RequestRow(entry: NetworkEntry, columns: ListColumns, selected: Boolean, onClick: () -> Unit) {
    val strings = LocalStrings.current
    val colors = MaterialTheme.colorScheme
    val summary = remember(entry, strings) { entry.summary(strings) }
    Row(
        Modifier
            .fillMaxWidth()
            .height(ROW_HEIGHT)
            .background(if (selected) colors.secondaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (columns.time) Cell(summary.time, TIME_WIDTH, color = colors.onSurfaceVariant)
        Cell(summary.method, METHOD_WIDTH, color = methodColor(entry.method), weight = FontWeight.SemiBold)
        Text(
            remember(summary.url, columns.host, colors) {
                val url = urlText(summary.url, colors.onSurfaceVariant)
                if (columns.host) url else url.subSequence(pathStart(summary.url), url.length)
            },
            Modifier.weight(1f).padding(end = 12.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium,
        )
        StatusCell(summary.status, entry.outcome)
        if (columns.duration) Cell(summary.duration, DURATION_WIDTH, align = TextAlign.End, color = colors.onSurfaceVariant)
        if (columns.size) Cell(summary.size, SIZE_WIDTH, align = TextAlign.End, color = colors.onSurfaceVariant)
    }
    HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.6f))
}

/** The status of a request. Errors are tinted so that they stand out in a long list. */
@Composable
private fun StatusCell(text: String, outcome: Outcome) {
    val color = statusColor(outcome)
    val isError = outcome is Outcome.Failed || outcome is Outcome.Completed && outcome.statusCode >= 400
    // The tint reaches out of the column by its padding, so the text lines up with the rows that have none.
    Box(Modifier.width(STATUS_WIDTH)) {
        if (isError) Badge(text, color, Modifier.offset(x = (-6).dp)) else Cell(text, STATUS_WIDTH, color = color, weight = FontWeight.SemiBold)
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
        style = MaterialTheme.typography.bodySmall,
    )
}

/**
 * Where the host of [url] ends: its path, or its query or fragment when it has no path. 0 if there is nothing after the
 * host. A `/` inside the query or fragment does not count.
 */
internal fun pathStart(url: String): Int {
    val hostStart = url.indexOf("://").let { if (it < 0) 0 else it + 3 }
    val end = url.indexOfAny(charArrayOf('/', '?', '#'), hostStart)
    return end.coerceAtLeast(0)
}

/** [url] with the scheme and host in [hostColor], so the path, which tells requests apart, stands out. */
internal fun urlText(url: String, hostColor: Color): AnnotatedString = buildAnnotatedString {
    append(url)
    val path = pathStart(url)
    if (path > 0) addStyle(SpanStyle(color = hostColor), 0, path)
}

@Composable
@ReadOnlyComposable
fun methodColor(method: String): Color = when (method.uppercase()) {
    "GET" -> hostColors.info
    "POST" -> hostColors.success
    "PUT", "PATCH" -> hostColors.warning
    "DELETE" -> hostColors.danger
    else -> hostColors.violet
}

@Composable
@ReadOnlyComposable
fun statusColor(outcome: Outcome): Color = when (outcome) {
    Outcome.Pending, Outcome.Interrupted -> hostColors.neutral
    is Outcome.Failed -> hostColors.danger
    is Outcome.Completed -> when (outcome.statusCode) {
        in 200..299 -> hostColors.success
        in 300..399 -> hostColors.info
        in 400..499 -> hostColors.warning
        in 500..599 -> hostColors.danger
        else -> hostColors.neutral
    }
}
