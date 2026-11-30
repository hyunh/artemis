package hyunh.artemis.host.layout

/**
 * 화면 좌표 ([x], [y]) 아래에 보이는 노드들. 고를 순서대로 놓는다.
 *
 * 위 창의 노드가 아래 창의 노드보다 먼저다. 같은 창 안에서는 나중에 그려진 노드가 먼저다. 자식은 부모 뒤에
 * 그려지므로, 겹친 것이 없으면 가장 안쪽 노드가 먼저 오고, 형제가 겹치면 위에 그려진 쪽이 먼저 온다.
 *
 * 그 점이 창이나 조상 가운데 하나라도 벗어나면 그 노드는 넣지 않는다. 스크롤해서 밖으로 나간 자식은 좌표가
 * 다른 노드 위에 걸쳐 있어도 보이지 않기 때문이다. 보이지 않는 노드(자신이나 조상이 INVISIBLE·GONE)도 넣지
 * 않는다.
 */
fun LayoutTree.nodesAt(x: Int, y: Int): List<NodeRef> = buildList {
    for (window in windows.asReversed()) {
        if (!window.capture.bounds.contains(x, y)) continue
        val hits = ArrayList<Int>()
        val stack = ArrayDeque<Int>()
        window.roots.forEach(stack::addLast)
        while (stack.isNotEmpty()) {
            val id = stack.removeLast()
            val node = window.node(id) ?: continue
            // 점을 벗어난 노드와 숨은 노드는 그 자손까지 건너뛴다.
            if (!node.bounds.contains(x, y) || window.isHidden(id)) continue
            hits += id
            window.childrenOf(id).forEach(stack::addLast)
        }
        hits.sortedByDescending(window::orderOf).forEach { add(NodeRef(window.index, it)) }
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
