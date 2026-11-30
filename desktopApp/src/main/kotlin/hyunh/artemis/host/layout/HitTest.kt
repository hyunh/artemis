package hyunh.artemis.host.layout

import hyunh.artemis.core.LayoutNode

/**
 * 화면 좌표 ([x], [y]) 아래에 있는 노드들. 고를 순서대로 놓는다.
 *
 * 위 창의 노드가 아래 창의 노드보다 먼저다. 같은 창 안에서는 더 안쪽(깊은) 노드가 먼저이고, 깊이가 같으면
 * 나중에 그려진 노드가 먼저다. 보이지 않는 노드(자신이나 조상이 INVISIBLE·GONE)는 넣지 않는다.
 */
fun LayoutTree.nodesAt(x: Int, y: Int): List<NodeRef> = buildList {
    for (window in windows.asReversed()) {
        window.nodes
            .filter { it.bounds.contains(x, y) && !window.isHidden(it.id) }
            .sortedWith(compareByDescending<LayoutNode> { window.depthOf(it.id) }.thenByDescending { window.orderOf(it.id) })
            .forEach { add(NodeRef(window.index, it.id)) }
    }
}

/**
 * 스크린샷의 한 점을 눌러 고른 결과.
 *
 * 같은 노드들 위를 다시 누르면 다음 후보로 넘어간다. 겹쳐서 가려진 노드나 바깥 노드도 이렇게 고를 수 있다.
 */
data class PointPick(val candidates: List<NodeRef>, val index: Int) {
    val selected: NodeRef? get() = candidates.getOrNull(index)

    companion object {
        /** [candidates]에서 고른다. [previous]와 후보가 같으면 그다음 것을, 아니면 첫 번째를 고른다. */
        fun next(candidates: List<NodeRef>, previous: PointPick?): PointPick =
            if (previous != null && candidates.isNotEmpty() && previous.candidates == candidates) {
                PointPick(candidates, (previous.index + 1) % candidates.size)
            } else {
                PointPick(candidates, 0)
            }
    }
}
