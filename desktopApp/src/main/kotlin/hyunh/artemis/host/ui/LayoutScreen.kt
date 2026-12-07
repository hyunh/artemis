package hyunh.artemis.host.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.HorizontalScrollbar
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import hyunh.artemis.host.layout.CaptureStatus
import hyunh.artemis.host.layout.LayoutSnapshot
import hyunh.artemis.host.layout.LayoutState
import hyunh.artemis.host.layout.NodeRef
import hyunh.artemis.host.layout.PointPick
import hyunh.artemis.host.layout.TreeRow
import hyunh.artemis.host.layout.Viewport
import hyunh.artemis.host.layout.contentArea
import hyunh.artemis.host.layout.highlightArea
import hyunh.artemis.host.layout.nodesAt
import hyunh.artemis.host.layout.screenshotArea
import kotlin.math.roundToInt
import kotlin.time.Duration

private val TREE_WIDTH = 340.dp
private val PROPERTIES_WIDTH = 340.dp
private const val MAX_INDENT_LEVELS = 40

/** Minimum width of the name column. However deep the tree, at least this much of the name is visible. */
private val TREE_LABEL_WIDTH = 280.dp

/** Indent of a tree row. No further indent beyond [MAX_INDENT_LEVELS]. */
internal fun indentOf(depth: Int): Dp = 8.dp + 12.dp * depth.coerceIn(0, MAX_INDENT_LEVELS)

/**
 * Width of the tree content when the deepest row is at [maxDepth]: indent plus the collapse toggle plus the name
 * column, and never narrower than the panel.
 */
internal fun treeContentWidth(maxDepth: Int): Dp = maxOf(TREE_WIDTH, indentOf(maxDepth) + 20.dp + TREE_LABEL_WIDTH)

private val WINDOW_OUTLINE = Color(0xFF9E9E9E)
private val HIGHLIGHT = Color(0xFF1E88E5)

/** Minimum side of the highlight, so even a tiny selected node is visible. */
private val HIGHLIGHT_MIN_SIZE = 8.dp

/** Capture bar, node tree, screenshot and property panel. */
@Composable
fun LayoutScreen(state: LayoutState, timeout: Duration, onCapture: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier) {
        CaptureBar(state, timeout, onCapture)
        HorizontalDivider()
        val snapshot = state.snapshot
        if (snapshot == null) {
            Text(
                "'캡처'를 누르면 앱의 지금 화면을 가져옵니다.",
                Modifier.padding(32.dp),
                style = MaterialTheme.typography.titleMedium,
            )
        } else {
            CaptureView(snapshot, Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun CaptureBar(state: LayoutState, timeout: Duration, onCapture: () -> Unit) {
    val status = state.status
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            OutlinedButton(onClick = onCapture, enabled = status !is CaptureStatus.Pending) { Text("캡처") }
            when {
                status is CaptureStatus.Pending -> Text(CAPTURE_PENDING_TEXT)
                state.snapshot != null -> Text(state.snapshot.summary(), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (status is CaptureStatus.Failed) {
            val message = status.failure.toMessage(timeout)
            Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
                Text("${message.cause} ${message.action}", Modifier.padding(horizontal = 12.dp, vertical = 6.dp))
            }
        }
        state.snapshot?.notes?.forEach { note ->
            Text("· $note", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun CaptureView(snapshot: LayoutSnapshot, modifier: Modifier) {
    val tree = snapshot.tree
    var selected by remember(snapshot) { mutableStateOf<NodeRef?>(null) }
    var collapsed by remember(snapshot) { mutableStateOf(emptySet<NodeRef>()) }
    var lastPick by remember(snapshot) { mutableStateOf<PointPick?>(null) }
    // Picking on the screenshot scrolls the tree to that row. Picking in the tree does not scroll.
    var scrollRequest by remember(snapshot) { mutableIntStateOf(0) }
    val rows = remember(snapshot, collapsed) { tree.visibleRows(collapsed) }

    Row(modifier) {
        NodeTree(
            rows = rows,
            selected = selected,
            scrollRequest = scrollRequest,
            onSelect = {
                selected = it
                lastPick = null
            },
            onToggle = { ref -> collapsed = if (ref in collapsed) collapsed - ref else collapsed + ref },
            modifier = Modifier.width(TREE_WIDTH).fillMaxHeight(),
        )
        VerticalDivider()
        Box(Modifier.weight(1f).fillMaxHeight().background(MaterialTheme.colorScheme.surfaceVariant).padding(16.dp)) {
            ScreenshotCanvas(
                snapshot = snapshot,
                selected = selected,
                onTap = { x, y ->
                    val pick = PointPick.next(tree.nodesAt(x, y), lastPick)
                    lastPick = pick
                    selected = pick.selected
                    pick.selected?.let { ref -> collapsed = collapsed - tree.ancestors(ref).toSet() }
                    scrollRequest++
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
        VerticalDivider()
        Properties(snapshot, selected, Modifier.width(PROPERTIES_WIDTH).fillMaxHeight())
    }
}

@Composable
private fun NodeTree(
    rows: List<TreeRow>,
    selected: NodeRef?,
    scrollRequest: Int,
    onSelect: (NodeRef) -> Unit,
    onToggle: (NodeRef) -> Unit,
    modifier: Modifier,
) {
    val listState = rememberLazyListState()
    val currentRows by rememberUpdatedState(rows)
    LaunchedEffect(scrollRequest) {
        if (scrollRequest == 0) return@LaunchedEffect
        val index = currentRows.indexOfFirst { it is TreeRow.Node && it.ref == selected }
        if (index >= 0) listState.animateScrollToItem(index)
    }
    // So the name column does not shrink in a deep tree, widen the content to fit the deepest row and scroll
    // horizontally.
    val contentWidth = remember(rows) { treeContentWidth(rows.maxOfOrNull { (it as? TreeRow.Node)?.depth ?: 0 } ?: 0) }
    val horizontal = rememberScrollState()
    Box(modifier) {
        Box(Modifier.fillMaxSize().horizontalScroll(horizontal)) {
            LazyColumn(Modifier.width(contentWidth).fillMaxHeight(), state = listState) {
                itemsIndexed(rows, key = { _, row -> row.key }) { _, row ->
                    when (row) {
                        is TreeRow.Window -> Text(
                            "창 ${row.index + 1} · ${row.title}",
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        is TreeRow.Node -> NodeRow(row, row.ref == selected, onSelect, onToggle)
                    }
                }
            }
        }
        VerticalScrollbar(rememberScrollbarAdapter(listState), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        HorizontalScrollbar(rememberScrollbarAdapter(horizontal), Modifier.align(Alignment.BottomStart).fillMaxWidth())
    }
}

private val TreeRow.key: Any
    get() = when (this) {
        is TreeRow.Window -> "window-$index"
        is TreeRow.Node -> ref
    }

@Composable
private fun NodeRow(row: TreeRow.Node, selected: Boolean, onSelect: (NodeRef) -> Unit, onToggle: (NodeRef) -> Unit) {
    val background = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent
    Row(
        Modifier.fillMaxWidth().background(background).clickable { onSelect(row.ref) }.padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width(indentOf(row.depth)))
        val toggle = Modifier.width(20.dp)
        if (row.hasChildren) {
            Text(if (row.collapsed) "▸" else "▾", toggle.clickable { onToggle(row.ref) })
        } else {
            Spacer(toggle)
        }
        Text(
            nodeLabel(row.node),
            Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
        )
        if (row.detached) {
            Text(
                "부모 없음",
                Modifier.padding(horizontal = 8.dp),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

/**
 * Draws each window's screenshot layered at its screen coordinates (bottom window first). A window without a screenshot
 * is drawn as an outline only. Highlights the selected node on top, and converts a tapped point to screen coordinates
 * and passes it to [onTap].
 */
@Composable
private fun ScreenshotCanvas(
    snapshot: LayoutSnapshot,
    selected: NodeRef?,
    onTap: (x: Int, y: Int) -> Unit,
    modifier: Modifier,
) {
    val area = remember(snapshot) { contentArea(snapshot.capture.windows) }
    val currentOnTap by rememberUpdatedState(onTap)
    Canvas(
        modifier.clipToBounds().pointerInput(snapshot) {
            detectTapGestures { point ->
                val content = area ?: return@detectTapGestures
                val viewport = Viewport.fit(content, Size(size.width.toFloat(), size.height.toFloat()))
                val (x, y) = viewport.toScreen(point)
                currentOnTap(x, y)
            }
        },
    ) {
        val content = area ?: return@Canvas
        val viewport = Viewport.fit(content, size)
        snapshot.capture.windows.forEachIndexed { index, window ->
            val image = snapshot.images.getOrNull(index)
            val shot = window.screenshot
            if (image != null && shot != null) {
                val target = viewport.toView(window.screenshotArea(shot))
                drawImage(
                    image = image,
                    srcOffset = IntOffset.Zero,
                    srcSize = IntSize(image.width, image.height),
                    dstOffset = IntOffset(target.left.toPixel(), target.top.toPixel()),
                    dstSize = IntSize(target.width.toPixel().coerceAtLeast(1), target.height.toPixel().coerceAtLeast(1)),
                    filterQuality = FilterQuality.Medium,
                )
            } else {
                // No outline for windows with a screenshot, so they look exactly like the device screen. Only windows
                // without one
    // show their place as an outline.
                outline(viewport.toView(window.bounds), WINDOW_OUTLINE, 1f)
            }
        }
        selected?.let(snapshot.tree::node)?.let { node ->
            val rect = highlightArea(viewport.toView(node.bounds), HIGHLIGHT_MIN_SIZE.toPx())
            drawRect(HIGHLIGHT.copy(alpha = 0.25f), rect.topLeft, rect.size)
            outline(rect, HIGHLIGHT, 2f)
        }
    }
}

private fun DrawScope.outline(rect: androidx.compose.ui.geometry.Rect, color: Color, width: Float) =
    drawRect(color, Offset(rect.left, rect.top), rect.size, style = Stroke(width))

/** Rounded integer pixels. Even absurdly large values are clamped to the integer range without throwing. */
private fun Float.toPixel(): Int = if (isNaN()) 0 else roundToInt()

@Composable
private fun Properties(snapshot: LayoutSnapshot, selected: NodeRef?, modifier: Modifier) {
    val node = selected?.let(snapshot.tree::node)
    Box(modifier) {
        if (node == null) {
            Text(
                "트리나 스크린샷에서 노드를 고르세요. 같은 곳을 다시 누르면 그 아래 겹친 노드로 넘어갑니다.",
                Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Box
        }
        val window = snapshot.capture.windows.getOrNull(selected.window)?.title.orEmpty()
        val sections = remember(snapshot, node, window) { propertySections(node, window, snapshot.capture.density) }
        val scroll = rememberScrollState()
        SelectionContainer {
            Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                sections.forEach { section ->
                    Text(section.title, fontWeight = FontWeight.SemiBold)
                    section.rows.forEach { (name, value) ->
                        Column {
                            Text(name, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(value, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                    }
                }
            }
        }
        VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}
