package hyunh.artemis.host.layout

import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.Rect
import hyunh.artemis.core.WindowCapture

/** Which tree the Compose parts of the screen show as. */
enum class TreeMode {
    /** The Composition tree (FR-LAY-07): Composable calls, where the capture has them. */
    Composables,

    /** The semantics tree (FR-LAY-08). */
    Semantics,
}

/**
 * One capture as the tree shows it: in [mode], with library-internal Composables shown or not.
 *
 * In [TreeMode.Composables], each Compose View whose composition was recorded shows its Composables instead of its
 * semantics nodes. A Composable still reaches the semantics of the layout it draws through [linkedSemantics]. Views
 * placed inside Compose move from the semantics node enclosing them to the smallest Composable enclosing them. A Compose
 * View without a recorded composition keeps its semantics nodes.
 *
 * Hidden library Composables give their place to their children, which move up to the nearest shown Composable.
 */
class LayoutView(val snapshot: LayoutSnapshot, val mode: TreeMode, val showLibrary: Boolean) {
    private val windows = snapshot.capture.windows

    /** Whether the capture carries Composables at all, so the choice of mode means something. */
    val hasComposables: Boolean = windows.any { it.composables.isNotEmpty() }

    val tree: LayoutTree =
        if (mode == TreeMode.Composables && hasComposables) LayoutTree(windows.map(::composableWindow)) else snapshot.tree

    /** Every node of the capture by key, whether shown or not, with its window. */
    private val everyNode: Map<Long, Pair<Int, LayoutNode>> = buildMap {
        windows.forEachIndexed { index, window ->
            (window.nodes + window.composables).forEach { if (it.key != LayoutNode.NO_KEY) put(it.key, index to it) }
        }
    }

    /** The semantics node [node] (a Composable in window [window]) is linked to, or `null`. */
    fun linkedSemantics(window: Int, node: LayoutNode): LayoutNode? {
        val id = node.composable?.semanticsNodeId?.takeIf { it != 0 } ?: return null
        return windows.getOrNull(window)?.nodes?.firstOrNull { it.id == id && it.kind == NodeKind.Compose }
    }

    /**
     * Where a node that is not in [tree] went, as a key in [tree]: a hidden library Composable to the nearest shown
     * Composable above it, a Composable to its semantics node in the semantics tree, and a semantics node to the
     * deepest Composable drawing it in the Composable tree. A Composable that reaches none of these goes to the View
     * drawing its composition. `null` if it cannot be placed.
     */
    fun redirect(key: Long): Long? {
        if (tree.refOf(key) != null) return key
        val (windowIndex, node) = everyNode[key] ?: return null
        val window = windows[windowIndex]
        return when (node.kind) {
            NodeKind.Composable -> {
                // Up the Composables until one is shown, or one links to a semantics node shown instead.
                val byId = window.composables.associateBy { it.id }
                var current = node
                while (true) {
                    if (tree.refOf(current.key) != null) return current.key
                    linkedSemantics(windowIndex, current)?.let { linked -> if (tree.refOf(linked.key) != null) return linked.key }
                    current = byId[current.parentId] ?: break
                }
                // Up to the View drawing the composition.
                window.nodes.firstOrNull { it.id == current.parentId }?.key?.takeIf { tree.refOf(it) != null }
            }
            NodeKind.Compose -> {
                val drawing = window.composables.lastOrNull { it.composable?.semanticsNodeId == node.id } ?: return null
                redirect(drawing.key)
            }
            NodeKind.View -> null
        }
    }

    private fun composableWindow(window: WindowCapture): WindowCapture {
        if (window.composables.isEmpty()) return window
        val nodesById = window.nodes.associateBy { it.id }
        val composablesById = window.composables.associateBy { it.id }
        // Compose Views whose composition was recorded: the Views the composition roots sit under.
        val hosts = window.composables.mapNotNullTo(HashSet()) { nodesById[it.parentId]?.takeIf { p -> p.kind == NodeKind.View }?.id }

        fun hostOf(node: LayoutNode): Int? {
            var current: LayoutNode? = node
            while (current != null && current.kind != NodeKind.View) current = nodesById[current.parentId]
            return current?.id?.takeIf { it in hosts }
        }

        fun shown(node: LayoutNode) = showLibrary || node.composable?.library != true

        // The parent a Composable shows under: the nearest shown Composable above it, or the View it sits under.
        fun shownParent(node: LayoutNode): Int {
            var parent = node.parentId
            while (true) {
                val above = composablesById[parent] ?: return parent
                if (shown(above)) return parent
                parent = above.parentId
            }
        }

        val composables = window.composables.filter(::shown).map { it.copy(parentId = shownParent(it)) }
        val replaced = window.nodes.filter { it.kind == NodeKind.Compose && hostOf(it) != null }.mapTo(HashSet()) { it.id }
        val nodes = window.nodes.mapNotNull { node ->
            when {
                node.id in replaced -> null
                // A View inside Compose was under a semantics node: it moves under the Composable enclosing it.
                node.kind == NodeKind.View && node.parentId in replaced -> {
                    val host = hostOf(nodesById.getValue(node.parentId)) ?: node.parentId
                    node.copy(parentId = smallestEnclosing(composables, node.bounds, host, composablesById)?.id ?: host)
                }
                else -> node
            }
        }
        return window.copy(nodes = nodes + composables, composables = emptyList())
    }

    /** The smallest of [candidates] under View [host] enclosing [bounds]; on equal area, the later (deeper) one. */
    private fun smallestEnclosing(candidates: List<LayoutNode>, bounds: Rect, host: Int, all: Map<Int, LayoutNode>): LayoutNode? {
        fun hostOf(node: LayoutNode): Int {
            var current = node
            while (true) current = all[current.parentId] ?: return current.parentId
        }
        var best: LayoutNode? = null
        for (candidate in candidates) {
            val b = candidate.bounds
            if (b.left > bounds.left || b.top > bounds.top || b.right < bounds.right || b.bottom < bounds.bottom) continue
            if (hostOf(candidate) != host) continue
            if (best == null || b.area <= best.bounds.area) best = candidate
        }
        return best
    }

    private val Rect.area: Long get() = width.toLong() * height.toLong()
}
