package hyunh.artemis.host.layout

import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.Rect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LayoutTreeTest {
    private val box = Rect(0, 0, 10, 10)

    private fun LayoutTree.nodeRows(collapsed: Set<NodeRef> = emptySet()) =
        visibleRows(collapsed).filterIsInstance<TreeRow.Node>()

    private fun LayoutTree.outline(collapsed: Set<NodeRef> = emptySet()) =
        visibleRows(collapsed).map {
            when (it) {
                is TreeRow.Window -> "[${it.title}]"
                is TreeRow.Node -> "  ".repeat(it.depth) + it.ref.id + if (it.detached) "!" else ""
            }
        }

    @Test
    fun `FR-LAY-05 FR-LAY-08 builds a tree with roots per window from a flat node list`() {
        val tree = LayoutTree(
            listOf(
                window("Main", SCREEN, view(1, 0, box), view(2, 1, box), view(3, 2, box), view(4, 1, box)),
                window("Dialog", SCREEN, compose(1, 0, box), compose(2, 1, box)),
            ),
        )
        assertEquals(listOf("[Main]", "1", "  2", "    3", "  4", "[Dialog]", "1", "  2"), tree.outline())
        assertEquals(6, tree.nodeCount)
        assertEquals(listOf(NodeRef(0, 1), NodeRef(0, 2)), tree.ancestors(NodeRef(0, 3)))
        assertEquals(emptyList(), tree.ancestors(NodeRef(1, 1)))
    }

    @Test
    fun `FR-LAY-05 descendants of a collapsed node are not in the rows`() {
        val tree = LayoutTree(listOf(window("Main", SCREEN, view(1, 0, box), view(2, 1, box), view(3, 2, box), view(4, 1, box))))
        assertEquals(listOf("[Main]", "1", "  2", "  4"), tree.outline(setOf(NodeRef(0, 2))))
        val row = tree.nodeRows(setOf(NodeRef(0, 2))).first { it.ref.id == 2 }
        assertTrue(row.hasChildren)
        assertTrue(row.collapsed)
        assertFalse(tree.nodeRows().first { it.ref.id == 4 }.hasChildren)
    }

    @Test
    fun `NFR-REL-05 a node whose parent is missing is promoted to a root and marked`() {
        val tree = LayoutTree(listOf(window("Main", SCREEN, view(1, 0, box), view(2, 99, box), view(3, 2, box))))
        assertEquals(listOf("[Main]", "1", "2!", "  3"), tree.outline())
    }

    @Test
    fun `NFR-REL-05 cycles are broken so every node appears exactly once`() {
        val tree = LayoutTree(
            listOf(
                window(
                    "Main",
                    SCREEN,
                    view(1, 0, box),
                    view(5, 5, box), // its own parent
                    view(2, 3, box), // 2 → 3 → 2
                    view(3, 2, box),
                    view(4, 3, box),
                ),
            ),
        )
        assertEquals(listOf("[Main]", "1", "5!", "2!", "  3", "    4"), tree.outline())
        assertEquals(listOf(NodeRef(0, 2), NodeRef(0, 3)), tree.ancestors(NodeRef(0, 4)))
    }

    @Test
    fun `NFR-REL-05 a repeated id uses only the first node`() {
        val tree = LayoutTree(listOf(window("Main", SCREEN, view(1, 0, box, name = "First"), view(1, 0, box, name = "Second"))))
        assertEquals(listOf("First"), tree.nodeRows().map { it.node.name })
    }

    @Test
    fun `NFR-REL-05 a very deep tree does not overflow the stack`() {
        val depth = 100_000
        val nodes = (1..depth).map { view(it, if (it == 1) LayoutNode.NO_PARENT else it - 1, box) }
        val tree = LayoutTree(listOf(window("Main", SCREEN, *nodes.toTypedArray())))
        val rows = tree.nodeRows()
        assertEquals(depth, rows.size)
        assertEquals(depth - 1, rows.last().depth)
        assertEquals(depth - 1, tree.ancestors(NodeRef(0, depth)).size)
    }

    @Test
    fun `FR-LAY-05 a window without nodes still shows its header row`() {
        val tree = LayoutTree(listOf(window("Empty", SCREEN)))
        assertEquals(listOf("[Empty]"), tree.outline())
        assertEquals(null, tree.node(NodeRef(0, 1)))
        assertEquals(null, tree.node(NodeRef(5, 1)))
    }
}
