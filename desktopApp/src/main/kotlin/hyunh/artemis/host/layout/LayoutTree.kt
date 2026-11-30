package hyunh.artemis.host.layout

import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.Visibility
import hyunh.artemis.core.WindowCapture

/** 캡처 안의 노드 하나를 가리킨다. 노드 id는 창마다 따로 본다. */
data class NodeRef(val window: Int, val id: Int)

/**
 * 캡처의 창들을 트리로 만든 것. [windows]는 받은 순서(아래 창부터 위 창)다.
 *
 * SDK가 보낸 목록이 어긋나 있어도 만들 수 있다. 부모가 목록에 없는 노드와, 순환에 걸려 어느 루트에서도
 * 닿지 않는 노드는 그 창의 루트로 올리고 [WindowTree.isDetached]로 표시한다. 같은 id가 다시 나오면 앞의 것만
 * 쓴다. 재귀를 쓰지 않으므로 아무리 깊어도 스택이 넘치지 않는다.
 */
class LayoutTree(captured: List<WindowCapture>) {
    val windows: List<WindowTree> = captured.mapIndexed(::WindowTree)

    fun node(ref: NodeRef): LayoutNode? = windows.getOrNull(ref.window)?.node(ref.id)

    val nodeCount: Int get() = windows.sumOf { it.size }

    /** [ref]의 조상들. 루트가 앞이고 [ref] 자신은 넣지 않는다. */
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
     * 화면에 보일 행. 창마다 머리 행 하나와 그 아래 노드들이다. [collapsed]에 든 노드의 자손은 넣지 않는다.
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
     * @property depth 창의 루트가 0
     * @property detached 부모를 찾지 못했거나 순환에 걸려 루트로 올린 노드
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

/** 창 하나의 트리. */
class WindowTree(val index: Int, val capture: WindowCapture) {
    private val byId = LinkedHashMap<Int, LayoutNode>()
    private val children = HashMap<Int, MutableList<Int>>()
    private val parents = HashMap<Int, Int>()
    private val depths = HashMap<Int, Int>()
    private val order = HashMap<Int, Int>()
    private val hidden = HashSet<Int>()
    private val detached = HashSet<Int>()

    /** 루트들. 정상 루트가 앞이고, 루트로 올린 노드가 그 뒤다. */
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
        // 루트에서 내려가며 실제로 닿은 간선만 트리에 남긴다. 이미 방문한 노드로 가는 간선은 순환이므로 버린다.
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
        // 남은 것은 순환에 걸린 노드다. 목록에서 먼저 나온 것을 루트로 올려 순환을 끊는다.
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

    /** 트리를 위에서부터 훑은 순서. 클수록 나중에 그려진다. */
    fun orderOf(id: Int): Int = order[id] ?: 0

    /** 자신이나 조상이 보이지 않는 상태(INVISIBLE·GONE)인가. */
    fun isHidden(id: Int): Boolean = id in hidden

    fun isDetached(id: Int): Boolean = id in detached

    val nodes: Collection<LayoutNode> get() = byId.values
}

private fun LayoutNode.isHidden(): Boolean = view?.visibility.let { it == Visibility.Invisible || it == Visibility.Gone }
