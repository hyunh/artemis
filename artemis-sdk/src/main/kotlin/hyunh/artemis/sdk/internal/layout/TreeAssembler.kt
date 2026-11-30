package hyunh.artemis.sdk.internal.layout

import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.Rect
import hyunh.artemis.core.SemanticsAttributes
import hyunh.artemis.core.ViewAttributes

/*
 * 메인 스레드에서 복사해 온 값(원시 스냅샷)과, 그것을 Host로 보낼 평평한 노드 목록으로 바꾸는 일.
 * Android 타입을 쓰지 않으므로 메인 스레드 밖에서 돌고, 기기 없이 테스트한다.
 */

/** View 하나에서 복사한 값. 좌표는 이미 화면 기준이다. */
internal class RawView(
    val bounds: Rect,
    val attributes: ViewAttributes,
    val role: ViewRole = ViewRole.Plain,
    val children: List<RawView> = emptyList(),
    /** [role]이 [ViewRole.ComposeRoot]일 때 semantics 트리의 루트들. 좌표는 이 View 기준이다. */
    val semantics: List<RawSemantics> = emptyList(),
)

/** 트리를 이을 때 따로 다루는 View. */
internal enum class ViewRole {
    Plain,

    /** Compose를 그리는 View(AndroidComposeView). semantics 트리를 자식으로 붙인다. */
    ComposeRoot,

    /** Compose 안에 넣은 View들을 담는 중간 컨테이너(AndroidViewsHandler). 트리에 넣지 않는다. */
    InteropContainer,
}

/**
 * Compose semantics 노드 하나에서 복사한 값. 좌표는 Compose를 그리는 View 기준 실수다.
 *
 * @property attributes 속성을 만든다. 메인 스레드에서 떠 온 사본을 읽어 문자열로 바꾸는 일이라 메인 스레드 밖에서 부른다
 */
internal class RawSemantics(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val attributes: () -> SemanticsAttributes,
    val children: List<RawSemantics> = emptyList(),
)

/**
 * 원시 스냅샷을 [LayoutNode] 목록으로 바꾼다. 부모가 자식보다 먼저 나온다.
 *
 * id는 캡처 전체(여러 창)에서 겹치지 않게 1부터 매긴다. 한 캡처에 인스턴스 하나를 쓴다.
 *
 * View와 Compose를 한 트리로 잇는다.
 * - View 안의 Compose: Compose를 그리는 View 노드 아래에 semantics 루트를 붙인다
 * - Compose 안의 View: 중간 컨테이너는 빼고, 넣은 View를 그 View를 감싸는 가장 작은 semantics 노드 아래에 둔다.
 *   그런 노드가 없으면 Compose를 그리는 View 아래에 둔다. Compose 내부 구조를 읽지 않고 좌표로 판단하므로
 *   Compose 버전에 묶이지 않는다
 */
internal class TreeAssembler {
    private var lastId = 0

    fun assemble(root: RawView): List<LayoutNode> = buildList { addView(root, LayoutNode.NO_PARENT) }

    private fun MutableList<LayoutNode>.addView(view: RawView, parentId: Int) {
        val id = ++lastId
        add(LayoutNode(id, parentId, NodeKind.View, simpleName(view.attributes.className), view.bounds, view = view.attributes))
        if (view.role != ViewRole.ComposeRoot) {
            for (child in view.children) addView(child, id)
            return
        }

        val semanticsNodes = mutableListOf<LayoutNode>()
        for (semantics in view.semantics) addSemantics(semantics, id, view, semanticsNodes)

        for (child in view.children) {
            if (child.role != ViewRole.InteropContainer) {
                addView(child, id)
                continue
            }
            for (embedded in child.children) {
                val parent = smallestContaining(semanticsNodes, embedded.bounds)?.id ?: id
                addView(embedded, parent)
            }
        }
    }

    private fun MutableList<LayoutNode>.addSemantics(
        semantics: RawSemantics,
        parentId: Int,
        root: RawView,
        collected: MutableList<LayoutNode>,
    ) {
        val bounds = screenRect(semantics.left, semantics.top, semantics.right, semantics.bottom, root.bounds.left, root.bounds.top)
        val attributes = semantics.attributes()
        val name = attributes.role ?: COMPOSE_NODE_NAME
        val node = LayoutNode(++lastId, parentId, NodeKind.Compose, name, bounds, semantics = attributes)
        add(node)
        collected += node
        for (child in semantics.children) addSemantics(child, node.id, root, collected)
    }

    /** [bounds]를 감싸는 노드 중 가장 작은 것. 넓이가 같으면 나중에 나온(더 깊은) 것. */
    private fun smallestContaining(nodes: List<LayoutNode>, bounds: Rect): LayoutNode? {
        var best: LayoutNode? = null
        for (node in nodes) {
            if (!node.bounds.encloses(bounds)) continue
            if (best == null || node.bounds.area <= best.bounds.area) best = node
        }
        return best
    }

    private fun Rect.encloses(other: Rect): Boolean =
        left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

    private val Rect.area: Long get() = width.toLong() * height.toLong()

    companion object {
        /** 역할이 없는 Compose 노드의 이름. */
        const val COMPOSE_NODE_NAME = "Node"
    }
}
