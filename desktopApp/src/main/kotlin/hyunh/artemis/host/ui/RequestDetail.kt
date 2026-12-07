package hyunh.artemis.host.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import hyunh.artemis.core.HttpHeader
import hyunh.artemis.host.network.BodyContent
import hyunh.artemis.host.network.CapturedBody
import hyunh.artemis.host.network.NetworkEntry
import hyunh.artemis.host.network.Outcome
import hyunh.artemis.host.network.bodyContent
import hyunh.artemis.host.network.displayLines
import hyunh.artemis.host.network.mimeType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class DetailTab(val label: String) { Request("요청"), Response("응답") }

/** The body to draw for one side (request or response). */
private class RenderedBody(val notes: List<String>, val lines: List<String>)

/** Summary of the selected request, and all headers and bodies of the request and response. */
@Composable
fun RequestDetail(entry: NetworkEntry, onClose: () -> Unit, modifier: Modifier = Modifier) {
    var tab by remember { mutableStateOf(DetailTab.Request) }
    Column(modifier) {
        Overview(entry, onClose)
        PrimaryTabRow(selectedTabIndex = tab.ordinal) {
            DetailTab.entries.forEach { item ->
                Tab(selected = item == tab, onClick = { tab = item }, text = { Text(item.label) })
            }
        }
        // Switching rows or tabs resets the scroll position and body state.
        key(entry.key, tab) {
            when (tab) {
                DetailTab.Request -> HeadersAndBody(entry.requestHeaders, entry.requestBody)
                DetailTab.Response -> when (val outcome = entry.outcome) {
                    is Outcome.Completed -> HeadersAndBody(outcome.headers, outcome.body)
                    else -> Text(
                        "받은 응답이 없습니다.",
                        Modifier.padding(12.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun Overview(entry: NetworkEntry, onClose: () -> Unit) {
    val summary = remember(entry) { entry.summary() }
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
        // Cap the height so a very long URL or failure reason does not push the headers and body away.
        SelectionContainer(Modifier.weight(1f)) {
            Column(
                Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("${entry.method} ${entry.url}", fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text("상태 ${summary.status}", color = statusColor(entry.outcome))
                    Text("시각 ${summary.time}")
                    Text("소요 시간 ${summary.duration}")
                    Text("응답 크기 ${summary.size}")
                }
                entry.outcome.explanation?.let { Text(it) }
            }
        }
        TextButton(onClick = onClose) { Text("닫기") }
    }
}

@Composable
private fun HeadersAndBody(headers: List<HttpHeader>, body: CapturedBody?) {
    // Decode and format large bodies off the UI thread.
    val rendered by produceState<RenderedBody?>(null, headers, body) {
        value = withContext(Dispatchers.Default) { render(headers, body) }
    }
    val listState = rememberLazyListState()
    Box(Modifier.fillMaxSize()) {
        SelectionContainer {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
                item { SectionTitle("헤더 (${headers.size})") }
                items(headers) { HeaderLine(it) }
                item {
                    HorizontalDivider(Modifier.padding(top = 8.dp))
                    SectionTitle("바디")
                }
                val current = rendered
                if (current == null) {
                    item { Note("불러오는 중…") }
                } else {
                    items(current.notes) { Note(it) }
                    items(current.lines) { line ->
                        Text(line, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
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

private fun render(headers: List<HttpHeader>, body: CapturedBody?): RenderedBody = try {
    val content = bodyContent(body, headers)
    val lines = if (content is BodyContent.Text) displayLines(content.text) else emptyList()
    RenderedBody(bodyNotes(body, content, mimeType(headers)), lines)
} catch (e: Exception) {
    // Keep a body that cannot be decoded from bringing down the Host.
    RenderedBody(listOf("바디를 표시하지 못했습니다: $e"), emptyList())
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun Note(text: String) {
    Text(
        text,
        Modifier.padding(bottom = 4.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun HeaderLine(header: HttpHeader) {
    Row(Modifier.padding(vertical = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(header.name, Modifier.width(160.dp), fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodySmall)
        if (header.masked) {
            Text(
                "가림",
                Modifier
                    .background(MaterialTheme.colorScheme.tertiaryContainer, RoundedCornerShape(4.dp))
                    .padding(horizontal = 6.dp),
                color = MaterialTheme.colorScheme.onTertiaryContainer,
                style = MaterialTheme.typography.labelSmall,
            )
        }
        Text(header.value, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
    }
}
