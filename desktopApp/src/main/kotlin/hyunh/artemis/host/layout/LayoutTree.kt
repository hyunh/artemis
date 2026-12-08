package hyunh.artemis.host.layout

import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.Visibility
import hyunh.artemis.core.WindowCapture

/** Points to one node in a capture. Node ids are scoped per window. */
data class NodeRef(val window: Int, val id: Int)

/**
 * The windows of a capture built into trees. [windows] is in the order received (bottom window to top window).
 *
 * It can be built even if the list from the SDK is inconsistent. A node whose parent is not in the list, and a node
 * caught in a cycle and unreachable from any root, is promoted to a root of its window and marked with
 * [WindowTree.isDetached]. If the same id appears again, only the first is used. No recursion is used, so the stack
 * cannot overflow however deep the tree is.
 */
class LayoutTree(captured: List<WindowCapture>) {
    val windows: List<WindowTree> = captured.mapIndexed(::WindowTree)

    fun node(ref: NodeRef): LayoutNode? = windows.getOrNull(ref.window)?.node(ref.id)

    /**
     * Node of each [LayoutNode.key]. Keys that appear more than once (only from a broken SDK) are left out, so a key
     * always points to one node.
     */
    private val byKey: Map<Long, NodeRef> = run {
        val found = HashMap<Long, NodeRef>()
        val repeated = HashSet<Long>()
        for (window in windows) {
            for (node in window.nodes) {
                if (node.key == LayoutNode.NO_KEY) continue
                if (found.put(node.key, NodeRef(window.index, node.id)) != null) repeated += node.key
            }
        }
        found - repeated
    }

    /** The node with [key], or `null` if no node in this capture has it. */
    fun refOf(key: Long): NodeRef? = byKey[key]

    /** The key of [ref], or [LayoutNode.NO_KEY] if it has none that points only to it. */
    fun keyOf(ref: NodeRef): Long {
        val key = node(ref)?.key ?: return LayoutNode.NO_KEY
        return if (byKey[key] == ref) key else LayoutNode.NO_KEY
    }

    val nodeCount: Int get() = windows.sumOf { it.size }

    /** The ancestors of [ref], root first. [ref] itself is not included. */
    fun ancestors(ref: NodeRef): List<NodeRef> {
        val window = windows.getOrNull(ref.window) ?: return emptyList()
        val path = ArrayList<NodeRef>()
        var current = window.parentOf(ref.id)
        while (current != null) {
            path += NodeRef(ref.window, current)
            current = window.parentOf(current)
        }
        return path.asReversed()
    }

    /**
     * The rows to show: for each window, one header row followed by its nodes. Descendants of nodes in [collapsed] are
     * left out.
     */
    fun visibleRows(collapsed: Set<NodeRef>): List<TreeRow> = buildList {
        for (window in windows) {
            add(TreeRow.Window(window.index, window.capture.title))
            val stack = ArrayDeque<Int>()
            window.roots.asReversed().forEach(stack::addLast)
            while (stack.isNotEmpty()) {
                val id = stack.removeLast()
                val ref = NodeRef(window.index, id)
                val children = window.childrenOf(id)
                val isCollapsed = ref in collapsed
                add(TreeRow.Node(ref, window.node(id)!!, window.depthOf(id), children.isNotEmpty(), isCollapsed, window.isDetached(id)))
                if (!isCollapsed) children.asReversed().forEach(stack::addLast)
            }
        }
    }
}

sealed interface TreeRow {
    data class Window(val index: Int, val title: String) : TreeRow

    /**
     * @property depth 0 for a root of the window
     * @property detached a node promoted to a root because its parent was not found or it was caught in a cycle
     */
    data class Node(
        val ref: NodeRef,
        val node: LayoutNode,
        val depth: Int,
        val hasChildren: Boolean,
        val collapsed: Boolean,
        val detached: Boolean,
    ) : TreeRow
}

/** The tree of one window. */
class WindowTree(val index: Int, val capture: WindowCapture) {
    private val byId = LinkedHashMap<Int, LayoutNode>()
    private val children = HashMap<Int, MutableList<Int>>()
    private val parents = HashMap<Int, Int>()
    private val depths = HashMap<Int, Int>()
    private val order = HashMap<Int, Int>()
    private val hidden = HashSet<Int>()
    private val detached = HashSet<Int>()

    /** The roots. Real roots come first, followed by nodes promoted to roots. */
    val roots: List<Int>

    init {
        for (node in capture.nodes) byId.putIfAbsent(node.id, node)

        val roots = ArrayList<Int>()
        val pending = HashMap<Int, MutableList<Int>>()
        for (node in byId.values) {
            val parent = node.parentId
            when {
                parent == LayoutNode.NO_PARENT -> roots += node.id
                parent == node.id || parent !in byId -> {
                    roots += node.id
                    detached += node.id
                }
                else -> pending.getOrPut(parent) { ArrayList() } += node.id
            }
        }

        var visitOrder = 0
        // Walk down from the roots and keep only the edges actually reached. An edge to an already visited node is a
        // cycle and is dropped.
        fun visit(root: Int) {
            val stack = ArrayDeque<Int>()
            stack.addLast(root)
            depths[root] = 0
            while (stack.isNotEmpty()) {
                val id = stack.removeLast()
                order[id] = visitOrder++
                val node = byId.getValue(id)
                val parent = parents[id]
                if (node.isHidden() || (parent != null && parent in hidden)) hidden += id
                val next = pending[id].orEmpty().filter { it !in depths }
                for (child in next) {
                    depths[child] = depths.getValue(id) + 1
                    parents[child] = id
                }
                if (next.isNotEmpty()) children[id] = next.toMutableList()
                next.asReversed().forEach(stack::addLast)
            }
        }
        roots.forEach(::visit)
        // What remains is caught in cycles. Promote the one that came first in the list to a root to break the cycle.
        for (id in byId.keys) {
            if (id !in depths) {
                roots += id
                detached += id
                visit(id)
            }
        }
        this.roots = roots
    }

    val size: Int get() = byId.size

    fun node(id: Int): LayoutNode? = byId[id]

    fun childrenOf(id: Int): List<Int> = children[id].orEmpty()

    fun parentOf(id: Int): Int? = parents[id]

    fun depthOf(id: Int): Int = depths[id] ?: 0

    /** The order of a top-down walk of the tree. Larger means drawn later. */
    fun orderOf(id: Int): Int = order[id] ?: 0

    /** Whether the node or one of its ancestors is not visible (INVISIBLE or GONE). */
    fun isHidden(id: Int): Boolean = id in hidden

    fun isDetached(id: Int): Boolean = id in detached

    val nodes: Collection<LayoutNode> get() = byId.values
}

private fun LayoutNode.isHidden(): Boolean = view?.visibility.let { it == Visibility.Invisible || it == Visibility.Gone }
