package hyunh.artemis.host.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import hyunh.artemis.core.HttpHeader
import hyunh.artemis.host.network.BodyContent
import hyunh.artemis.host.network.CapturedBody
import hyunh.artemis.host.network.NetworkEntry
import hyunh.artemis.host.network.Outcome
import hyunh.artemis.host.network.TextKind
import hyunh.artemis.host.network.bodyContent
import hyunh.artemis.host.network.displayLines
import hyunh.artemis.host.network.mimeType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class DetailTab { Request, Response }

/** The body to draw for one side (request or response). */
private class RenderedBody(val notes: List<String>, val lines: List<String>, val json: Boolean)

/** Summary of the selected request, and all headers and bodies of the request and response. */
@Composable
fun RequestDetail(entry: NetworkEntry, onClose: () -> Unit, modifier: Modifier = Modifier) {
    val strings = LocalStrings.current
    var tab by remember { mutableStateOf(DetailTab.Request) }
    Column(modifier) {
        Overview(entry, onClose)
        DetailTabs(tab, onSelect = { tab = it })
        // Switching rows or tabs resets the scroll position and body state.
        key(entry.key, tab) {
            when (tab) {
                DetailTab.Request -> HeadersAndBody(entry.requestHeaders, entry.requestBody)
                DetailTab.Response -> when (val outcome = entry.outcome) {
                    is Outcome.Completed -> HeadersAndBody(outcome.headers, outcome.body)
                    else -> EmptyState(HostIcons.Network, strings.noResponse)
                }
            }
        }
    }
}

@Composable
private fun DetailTabs(selected: DetailTab, onSelect: (DetailTab) -> Unit) {
    val strings = LocalStrings.current
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).selectableGroup()) {
        DetailTab.entries.forEach { item ->
            val on = item == selected
            Column(
                Modifier
                    .width(IntrinsicSize.Max)
                    .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                    .selectable(on, role = Role.Tab) { onSelect(item) },
            ) {
                Text(
                    if (item == DetailTab.Request) strings.request else strings.response,
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.labelLarge,
                    color = if (on) colors.primary else colors.onSurfaceVariant,
                )
                Box(Modifier.fillMaxWidth().height(2.dp).background(if (on) colors.primary else Color.Transparent))
            }
        }
    }
    HorizontalDivider()
}

@Composable
private fun Overview(entry: NetworkEntry, onClose: () -> Unit) {
    val strings = LocalStrings.current
    val summary = remember(entry, strings) { entry.summary(strings) }
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 8.dp)) {
        // Cap the height so a very long URL or failure reason does not push the headers and body away.
        SelectionContainer(Modifier.weight(1f)) {
            Column(
                Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Badge(entry.method, methodColor(entry.method))
                    Badge(summary.status, statusColor(entry.outcome))
                }
                Text(entry.url, style = MaterialTheme.typography.titleSmall)
                strings.explanation(entry.outcome)?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = statusColor(entry.outcome))
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Fact(strings.time, summary.time)
                    Fact(strings.duration, summary.duration)
                    Fact(strings.responseSize, summary.size)
                }
            }
        }
        IconAction(HostIcons.Close, strings.close, onClose)
    }
}

/** A small name with its value below. */
@Composable
private fun Fact(name: String, value: String) {
    Column {
        Text(name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun HeadersAndBody(headers: List<HttpHeader>, body: CapturedBody?) {
    val strings = LocalStrings.current
    // Decode and format large bodies off the UI thread.
    val rendered by produceState<RenderedBody?>(null, headers, body, strings) {
        value = withContext(Dispatchers.Default) { strings.render(headers, body) }
    }
    val listState = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
        SelectionContainer {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                item { SectionTitle(strings.headers(headers.size)) }
                items(headers) { HeaderLine(it) }
                item {
                    SectionTitle(strings.body)
                }
                val current = rendered
                if (current == null) {
                    item { Note(strings.loading) }
                } else {
                    items(current.notes) { Note(it) }
                    itemsIndexed(current.lines) { index, line ->
                        CodeLine(line, current.json, first = index == 0, last = index == current.lines.lastIndex)
                    }
                }
            }
        }
        VerticalScrollbar(
            adapter = rememberScrollbarAdapter(listState),
            modifier = Modifier.align(Alignment.CenterEnd).fillMaxHeight(),
        )
    }
}

private fun Strings.render(headers: List<HttpHeader>, body: CapturedBody?): RenderedBody = try {
    val content = bodyContent(body, headers)
    val lines = if (content is BodyContent.Text) displayLines(content.text) else emptyList()
    val json = content is BodyContent.Text && content.kind == TextKind.Json
    RenderedBody(bodyNotes(body, content, mimeType(headers)), lines, json)
} catch (e: Exception) {
    // Keep a body that cannot be decoded from bringing down the Host.
    RenderedBody(listOf(bodyNotShown(e.toString())), emptyList(), json = false)
}

/** One line of a body. The lines are drawn separately but share one box, rounded at its [first] and [last] line. */
@Composable
private fun CodeLine(line: String, json: Boolean, first: Boolean, last: Boolean) {
    val top = if (first) 8.dp else 0.dp
    val bottom = if (last) 8.dp else 0.dp
    val colors = hostColors.json
    Text(
        remember(line, json, colors) { if (json) highlightJson(line, colors) else AnnotatedString(line) },
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(top, top, bottom, bottom))
            .padding(start = 12.dp, end = 12.dp, top = top, bottom = bottom),
        fontFamily = FontFamily.Monospace,
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, Modifier.padding(top = 16.dp, bottom = 8.dp), style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        Modifier.padding(bottom = 6.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun HeaderLine(header: HttpHeader) {
    Row(Modifier.padding(vertical = 5.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            header.name,
            Modifier.width(140.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        if (header.masked) {
            Text(
                LocalStrings.current.masked,
                Modifier
                    .background(MaterialTheme.colorScheme.tertiaryContainer, RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp, vertical = 1.dp),
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        Text(header.value, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
    }
    HorizontalDivider()
}
