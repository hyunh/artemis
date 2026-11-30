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
import androidx.compose.material3.VerticalDivider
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

/** 필터 막대, 요청 목록, 고른 요청의 상세. */
@Composable
fun NetworkScreen(entries: List<NetworkEntry>, onClear: () -> Unit, modifier: Modifier = Modifier) {
    var filter by remember { mutableStateOf(NetworkFilter()) }
    var selectedKey by remember { mutableStateOf<Long?>(null) }

    // 행이 많아도 화면이 멈추지 않도록 거르기는 UI 스레드 밖에서 한다. 새 목록이 올 때마다 계산을 취소하면
    // 계산이 오래 걸릴 때 결과가 영영 나오지 않으므로, 하던 것을 마친 뒤 가장 최근 목록을 계산한다.
    val latest by rememberUpdatedState(entries)
    val filtered by produceState(FilteredList(entries, emptyList()), filter) {
        snapshotFlow { latest }.conflate().collect { current ->
            value = withContext(Dispatchers.Default) {
                FilteredList(filter.apply(current), methodOptions(current, filter.methods))
            }
        }
    }
    // 목록은 순번 순이라 이진 탐색으로 찾는다. 버려지거나 비워진 행이면 상세를 닫는다.
    val selected = selectedKey?.let { key ->
        entries.getOrNull(entries.binarySearchBy(key) { it.key })
    }

    Column(modifier) {
        FilterBar(filter, filtered.methods, countText(filtered.entries.size, entries.size, filter.isActive), { filter = it }, onClear)
        HorizontalDivider()
        Row(Modifier.fillMaxSize()) {
            RequestList(
                entries = filtered.entries,
                selectedKey = selected?.key,
                emptyText = if (entries.isEmpty()) "아직 받은 요청이 없습니다." else "필터에 맞는 요청이 없습니다.",
                onSelect = { selectedKey = it },
                // URL이 잘리지 않도록 목록을 상세보다 조금 넓게 둔다.
                modifier = Modifier.weight(1.2f).fillMaxHeight(),
            )
            if (selected != null) {
                VerticalDivider()
                RequestDetail(selected, onClose = { selectedKey = null }, Modifier.weight(1f).fillMaxHeight())
            }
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
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            InputField(filter.url, "URL 검색", { onChange(filter.copy(url = it)) }, Modifier.weight(1f))
            InputField(
                value = filter.statusCode,
                placeholder = "상태 코드",
                onValueChange = { text -> onChange(filter.copy(statusCode = text.filter(Char::isDigit).take(3))) },
                modifier = Modifier.width(120.dp),
            )
            MethodMenu(methods, filter.methods) { onChange(filter.copy(methods = it)) }
            OutlinedButton(onClick = onClear) { Text("비우기") }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusGroup.entries.forEach { group ->
                val on = group in filter.statuses
                FilterChip(
                    selected = on,
                    onClick = { onChange(filter.copy(statuses = if (on) filter.statuses - group else filter.statuses + group)) },
                    label = { Text(group.label) },
                )
            }
            if (filter.isActive) TextButton(onClick = { onChange(NetworkFilter()) }) { Text("필터 해제") }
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
 * 한 줄 입력칸. foundation의 [BasicTextField]로 그린다. 처음에는 material3와 foundation 버전이 맞지 않아
 * Material의 TextField가 그릴 때 죽었는데, 버전을 맞춘 지금은 Material의 TextField도 그릴 수 있다
 * (렌더링 테스트가 확인한다). 이 입력칸은 그 전에 만들어졌을 뿐이다.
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
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, enabled = methods.isNotEmpty()) {
            val label = if (selected.isEmpty()) "전체" else selected.sorted().joinToString(", ")
            Text("메서드: $label ▾", maxLines = 1)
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
    // 새 목록을 배치하기 전에 읽어야 직전 화면에서 맨 아래를 보고 있었는지 알 수 있다.
    val wasAtBottom = remember(entries) { Snapshot.withoutReadObservation { !listState.canScrollForward } }
    LaunchedEffect(entries) {
        // 다음 배치에 반영해 달라고만 한다. scrollToItem은 배치 도중에 불리면 예외를 던질 수 있다.
        if (wasAtBottom && entries.isNotEmpty()) listState.requestScrollToItem(entries.lastIndex)
    }

    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            HeaderCell("시각", TIME_WIDTH)
            HeaderCell("메서드", METHOD_WIDTH)
            Text("URL", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
            HeaderCell("상태", STATUS_WIDTH)
            HeaderCell("소요 시간", DURATION_WIDTH, TextAlign.End)
            HeaderCell("크기", SIZE_WIDTH, TextAlign.End)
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
    val summary = remember(entry) { entry.summary() }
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
