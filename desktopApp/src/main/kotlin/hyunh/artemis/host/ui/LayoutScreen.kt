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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import hyunh.artemis.core.LayoutNode
import hyunh.artemis.host.layout.CaptureStatus
import hyunh.artemis.host.layout.LayoutSelection
import hyunh.artemis.host.layout.LayoutSnapshot
import hyunh.artemis.host.layout.LayoutState
import hyunh.artemis.host.layout.LayoutTree
import hyunh.artemis.host.layout.LayoutView
import hyunh.artemis.host.layout.NodeRef
import hyunh.artemis.host.layout.PointPick
import hyunh.artemis.host.layout.RestartState
import hyunh.artemis.host.layout.TreeMode
import hyunh.artemis.host.layout.TreeRow
import hyunh.artemis.host.layout.Viewport
import hyunh.artemis.host.layout.contentArea
import hyunh.artemis.host.layout.highlightArea
import hyunh.artemis.host.layout.nodesAt
import hyunh.artemis.host.layout.screenshotArea
import kotlin.math.roundToInt
import kotlin.time.Duration

private const val MAX_INDENT_LEVELS = 40

private val TREE_ROW_HEIGHT = 24.dp

/** Minimum width of the name column. However deep the tree, at least this much of the name is visible. */
private val TREE_LABEL_WIDTH = 280.dp

/** Indent of a tree row. No further indent beyond [MAX_INDENT_LEVELS]. */
internal fun indentOf(depth: Int): Dp = 8.dp + 12.dp * depth.coerceIn(0, MAX_INDENT_LEVELS)

/**
 * Width of the tree content when the deepest row is at [maxDepth]: indent plus the collapse toggle plus the name
 * column, and never narrower than the [panel].
 */
internal fun treeContentWidth(maxDepth: Int, panel: Dp): Dp = maxOf(panel, indentOf(maxDepth) + 20.dp + TREE_LABEL_WIDTH)

/** Minimum side of the highlight, so even a tiny selected node is visible. */
private val HIGHLIGHT_MIN_SIZE = 8.dp

/** Capture bar, node tree and screenshot in the middle, and the properties of the selected node on the right. */
@Composable
fun LayoutScreen(
    state: LayoutState,
    timeout: Duration,
    onCapture: () -> Unit,
    modifier: Modifier = Modifier,
    onAutoRefreshChange: (Boolean) -> Unit = {},
    onCompositionChange: (Boolean) -> Unit = {},
    onRestartApp: () -> Unit = {},
    panes: PaneWidths = remember { PaneWidths() },
) {
    val strings = LocalStrings.current
    // How the tree shows Compose. Kept across captures.
    var mode by remember { mutableStateOf(TreeMode.Composables) }
    var showLibrary by remember { mutableStateOf(false) }
    val captureBar: @Composable () -> Unit = {
        CaptureBar(state, timeout, onCapture, onAutoRefreshChange, onCompositionChange, onRestartApp)
        HorizontalDivider()
    }
    val snapshot = state.snapshot
    if (snapshot == null) {
        DetailSplit(panes, modifier, detail = { DetailPlaceholder(strings.noCaptureSelected) }) {
            Column(Modifier.fillMaxSize()) {
                captureBar()
                EmptyState(HostIcons.Capture, strings.captureHint)
            }
        }
    } else {
        val view = remember(snapshot, mode, showLibrary) { LayoutView(snapshot, mode, showLibrary) }
        CaptureView(view, panes, captureBar, modifier, onModeChange = { mode = it }, onShowLibraryChange = { showLibrary = it })
    }
}

@Composable
private fun CaptureBar(
    state: LayoutState,
    timeout: Duration,
    onCapture: () -> Unit,
    onAutoRefreshChange: (Boolean) -> Unit,
    onCompositionChange: (Boolean) -> Unit,
    onRestartApp: () -> Unit,
) {
    val strings = LocalStrings.current
    val status = state.status
    val autoRefresh = state.autoRefresh
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // Wraps in a narrow window, so the switches stay reachable.
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            ToolButton(
                strings.capture,
                onCapture,
                icon = HostIcons.Capture,
                enabled = status !is CaptureStatus.Pending,
                primary = true,
            )
            LabeledSwitch(strings.autoRefresh, autoRefresh.enabled, onAutoRefreshChange)
            LabeledSwitch(strings.compositionTree, state.composition.enabled, onCompositionChange)
            val summary = if (status is CaptureStatus.Pending) strings.capturePending else state.snapshot?.let(strings::summary)
            summary?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (status is CaptureStatus.Failed) ProblemBanner(strings.captureFailure(status.failure, timeout))
        val notice = autoRefresh.notice
        if (autoRefresh.enabled && notice != null) {
            ProblemBanner(strings.autoRefreshNotice(notice))
        } else if (autoRefresh.enabled) {
            Text(strings.autoRefreshHint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        strings.compositionNotice(state)?.let { notice ->
            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(notice.text, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    if (notice.offersRestart) {
                        ToolButton(
                            strings.restartApp,
                            onRestartApp,
                            icon = HostIcons.Refresh,
                            enabled = state.composition.restart != RestartState.Restarting,
                        )
                    }
                }
            }
        }
        state.snapshot?.let(strings::notes)?.forEach { note ->
            Text("· $note", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun CaptureView(
    view: LayoutView,
    panes: PaneWidths,
    captureBar: @Composable () -> Unit,
    modifier: Modifier,
    onModeChange: (TreeMode) -> Unit,
    onShowLibraryChange: (Boolean) -> Unit,
) {
    val snapshot = view.snapshot
    val tree = view.tree
    // Kept across captures and carried over to each new one by node key, so a refresh keeps the selection (FR-LAY-11).
    // Switching how Compose is shown carries it over to the same element shown the other way.
    var held by remember { mutableStateOf(LayoutSelection()) }
    val selection = remember(tree, held) { held.moveTo(tree, view::redirect) }
    LaunchedEffect(selection) { held = selection }
    val selected = selection.selected
    var lastPick by remember(snapshot) { mutableStateOf<PointPick?>(null) }
    // Picking on the screenshot scrolls the tree to that row. Picking in the tree does not scroll.
    var scrollRequest by remember(snapshot) { mutableIntStateOf(0) }
    val rows = remember(tree, selection.collapsed) { tree.visibleRows(selection.collapsed) }

    DetailSplit(
        panes = panes,
        modifier = modifier,
        detail = { Properties(view, selected, selection.lost, Modifier.fillMaxSize()) },
    ) {
        Column(Modifier.fillMaxSize()) {
            captureBar()
            SplitRow(
                side = PanelSide.Start,
                width = { panes.tree },
                onWidthChange = { panes.tree = it },
                limits = TREE_LIMITS,
                panel = {
                    Column(Modifier.fillMaxSize()) {
                        if (view.hasComposables) {
                            TreeOptions(view, onModeChange, onShowLibraryChange)
                            HorizontalDivider()
                        }
                        NodeTree(
                            view = view,
                            rows = rows,
                            selected = selected,
                            scrollRequest = scrollRequest,
                            onSelect = {
                                held = selection.select(it)
                                lastPick = null
                            },
                            onToggle = { ref -> held = selection.toggle(ref) },
                            modifier = Modifier.fillMaxWidth().weight(1f),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth().weight(1f),
            ) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(20.dp)) {
                    ScreenshotCanvas(
                        snapshot = snapshot,
                        tree = tree,
                        selected = selected,
                        onTap = { x, y ->
                            val pick = PointPick.next(tree.nodesAt(x, y), lastPick)
                            lastPick = pick
                            val picked = selection.select(pick.selected)
                            held = pick.selected?.let(picked::reveal) ?: picked
                            scrollRequest++
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
        }
    }
}

/** Which tree Compose shows as, and whether library Composables are shown. */
@Composable
private fun TreeOptions(view: LayoutView, onModeChange: (TreeMode) -> Unit, onShowLibraryChange: (Boolean) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TreeMode.entries.forEach { mode -> ToggleChip(mode.label, view.mode == mode, onClick = { onModeChange(mode) }) }
        }
        if (view.mode == TreeMode.Composables) {
            LabeledSwitch(LocalStrings.current.showLibrary, view.showLibrary, onShowLibraryChange, Modifier.offset(x = (-6).dp))
        }
    }
}

@Composable
private fun NodeTree(
    view: LayoutView,
    rows: List<TreeRow>,
    selected: NodeRef?,
    scrollRequest: Int,
    onSelect: (NodeRef) -> Unit,
    onToggle: (NodeRef) -> Unit,
    modifier: Modifier,
) {
    val tree = view.tree
    val listState = rememberLazyListState()
    val currentRows by rememberUpdatedState(rows)
    LaunchedEffect(scrollRequest) {
        if (scrollRequest == 0) return@LaunchedEffect
        val index = currentRows.indexOfFirst { it is TreeRow.Node && it.ref == selected }
        if (index >= 0) listState.animateScrollToItem(index)
    }
    // So the name column does not shrink in a deep tree, widen the content to fit the deepest row and scroll
    // horizontally.
    val maxDepth = remember(rows) { rows.maxOfOrNull { (it as? TreeRow.Node)?.depth ?: 0 } ?: 0 }
    val horizontal = rememberScrollState()
    BoxWithConstraints(modifier) {
        val contentWidth = treeContentWidth(maxDepth, maxWidth)
        Box(Modifier.fillMaxSize().horizontalScroll(horizontal)) {
            LazyColumn(Modifier.width(contentWidth).fillMaxHeight(), state = listState) {
                itemsIndexed(rows, key = { _, row -> rowKey(tree, row) }) { _, row ->
                    when (row) {
                        is TreeRow.Window -> Text(
                            LocalStrings.current.window(row.index + 1, row.title),
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        is TreeRow.Node -> NodeRow(row, view.linkedSemantics(row.ref.window, row.node), row.ref == selected, onSelect, onToggle)
                    }
                }
            }
        }
        VerticalScrollbar(rememberScrollbarAdapter(listState), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        HorizontalScrollbar(rememberScrollbarAdapter(horizontal), Modifier.align(Alignment.BottomStart).fillMaxWidth())
    }
}

/**
 * Key of a tree row. A node with a key is keyed by it, so the list keeps its scroll position on the same nodes when a
 * refreshed capture numbers them differently.
 */
private fun rowKey(tree: LayoutTree, row: TreeRow): Any = when (row) {
    is TreeRow.Window -> "window-${row.index}"
    is TreeRow.Node -> tree.keyOf(row.ref).takeIf { it != LayoutNode.NO_KEY }?.let { "key-$it" } ?: row.ref
}

@Composable
private fun NodeRow(row: TreeRow.Node, linked: LayoutNode?, selected: Boolean, onSelect: (NodeRef) -> Unit, onToggle: (NodeRef) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .height(TREE_ROW_HEIGHT)
            .background(if (selected) colors.secondaryContainer else Color.Transparent)
            .clickable { onSelect(row.ref) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width(indentOf(row.depth)))
        val toggle = Modifier.width(20.dp).fillMaxHeight()
        if (row.hasChildren) {
            FoldArrow(open = !row.collapsed, toggle.clickable { onToggle(row.ref) })
        } else {
            Spacer(toggle)
        }
        val label = nodeLabel(row.node, linked)
        Text(
            // The node's own name first, and what tells it apart from others of that name in a second color.
            buildAnnotatedString {
                append(label)
                addStyle(SpanStyle(color = colors.onSurfaceVariant), row.node.name.length.coerceAtMost(label.length), label.length)
            },
            Modifier.weight(1f),
            color = when {
                selected -> colors.onSecondaryContainer
                row.node.composable?.library == true -> colors.onSurfaceVariant
                else -> Color.Unspecified
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
        )
        if (row.detached) {
            Text(
                LocalStrings.current.noParent,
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
    tree: LayoutTree,
    selected: NodeRef?,
    onTap: (x: Int, y: Int) -> Unit,
    modifier: Modifier,
) {
    val area = remember(snapshot) { contentArea(snapshot.capture.windows) }
    val currentOnTap by rememberUpdatedState(onTap)
    val colors = hostColors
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
                // without one show their place as an outline.
                outline(viewport.toView(window.bounds), colors.windowOutline, 1f)
            }
        }
        selected?.let(tree::node)?.let { node ->
            val rect = highlightArea(viewport.toView(node.bounds), HIGHLIGHT_MIN_SIZE.toPx())
            drawRect(colors.highlight.copy(alpha = 0.25f), rect.topLeft, rect.size)
            outline(rect, colors.highlight, 2.dp.toPx())
        }
    }
}

private fun DrawScope.outline(rect: androidx.compose.ui.geometry.Rect, color: Color, width: Float) =
    drawRect(color, Offset(rect.left, rect.top), rect.size, style = Stroke(width))

/** Rounded integer pixels. Even absurdly large values are clamped to the integer range without throwing. */
private fun Float.toPixel(): Int = if (isNaN()) 0 else roundToInt()

/** Width of the attribute name column in the property panel. */
private val PROPERTY_NAME_WIDTH = 140.dp

/**
 * The attributes of the selected node, one name and value per row. Rows such as padding expand to their sides; which
 * ones are expanded is kept while picking other nodes.
 */
@Composable
private fun Properties(view: LayoutView, selected: NodeRef?, lost: Boolean, modifier: Modifier) {
    val snapshot = view.snapshot
    val node = selected?.let(view.tree::node)
    var expanded by remember { mutableStateOf(emptySet<String>()) }
    Box(modifier) {
        if (node == null) {
            val strings = LocalStrings.current
            DetailPlaceholder(if (lost) strings.selectionLost else strings.pickNode)
            return@Box
        }
        val window = snapshot.capture.windows.getOrNull(selected.window)?.title.orEmpty()
        val linked = view.linkedSemantics(selected.window, node)
        val properties = remember(snapshot, node, window, linked) { properties(node, window, snapshot.capture.density, linked) }
        val scroll = rememberScrollState()
        Column(Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = 12.dp)) {
            PropertyTitle(nodeLabel(node, linked))
            properties.forEach { property ->
                val open = property.name in expanded
                PropertyRow(
                    property = property,
                    depth = 0,
                    expanded = open,
                    onToggle = { expanded = if (open) expanded - property.name else expanded + property.name },
                )
                if (open) property.children.forEach { PropertyRow(it, depth = 1) }
            }
        }
        VerticalScrollbar(rememberScrollbarAdapter(scroll), Modifier.align(Alignment.CenterEnd).fillMaxHeight())
    }
}

/** The selected node's name above its attributes. */
@Composable
private fun PropertyTitle(text: String) {
    SelectionContainer {
        Text(
            text,
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 10.dp),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
    HorizontalDivider()
}

/** One attribute: its name, and its value which can be selected and copied. A row with children toggles them on click. */
@Composable
private fun PropertyRow(property: Property, depth: Int, expanded: Boolean = false, onToggle: () -> Unit = {}) {
    val expandable = property.children.isNotEmpty()
    val indent = 16.dp * depth
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (expandable) Modifier.clickable(onClick = onToggle) else Modifier)
            .padding(start = 6.dp, end = 16.dp, top = 5.dp, bottom = 5.dp),
    ) {
        Spacer(Modifier.width(indent))
        if (expandable) FoldArrow(expanded, Modifier.width(20.dp).height(17.dp)) else Spacer(Modifier.width(20.dp))
        Text(
            property.label,
            Modifier.width(PROPERTY_NAME_WIDTH - indent).padding(end = 8.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // Only the value is selectable, so clicking a row with children still toggles it.
        SelectionContainer(Modifier.weight(1f)) {
            Text(property.value, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
    }
}
