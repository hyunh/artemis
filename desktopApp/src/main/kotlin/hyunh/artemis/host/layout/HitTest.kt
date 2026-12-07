package hyunh.artemis.host.layout

/**
 * The visible nodes under screen coordinate ([x], [y]), in the order they should be picked.
 *
 * Nodes in an upper window come before nodes in a lower window. Within one window, nodes drawn later come first.
 * Children are drawn after their parent, so with no overlap the innermost node comes first, and when siblings overlap
 * the one drawn on top comes first.
 *
 * A node is left out if the point falls outside its window or any of its ancestors, because a child scrolled out of
 * view is not visible even if its coordinates lie over another node. Invisible nodes (the node or an ancestor is
 * INVISIBLE or GONE) are left out too.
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
            // Skip nodes that miss the point and hidden nodes, along with their descendants.
            if (!node.bounds.contains(x, y) || window.isHidden(id)) continue
            hits += id
            window.childrenOf(id).forEach(stack::addLast)
        }
        hits.sortedByDescending(window::orderOf).forEach { add(NodeRef(window.index, it)) }
    }
}

/**
 * The result of picking by clicking a point on the screenshot.
 *
 * Clicking again over the same nodes moves to the next candidate. This is how covered or outer nodes can be picked too.
 */
data class PointPick(val candidates: List<NodeRef>, val index: Int) {
    val selected: NodeRef? get() = candidates.getOrNull(index)

    companion object {
        /** Picks from [candidates]: the next one if the candidates match [previous], otherwise the first. */
        fun next(candidates: List<NodeRef>, previous: PointPick?): PointPick =
            if (previous != null && candidates.isNotEmpty() && previous.candidates == candidates) {
                PointPick(candidates, (previous.index + 1) % candidates.size)
            } else {
                PointPick(candidates, 0)
            }
    }
}
