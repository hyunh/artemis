package hyunh.artemis.host.layout

import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.Rect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LayoutSelectionTest {
    private fun node(id: Int, parent: Int, key: Long) = LayoutNode(id, parent, NodeKind.View, "View$id", SCREEN, key = key)

    /** The same three Views (keys 10, 20, 30) numbered differently, as consecutive captures do. */
    private val first = LayoutTree(listOf(window("Main", SCREEN, node(1, 0, 10), node(2, 1, 20), node(3, 2, 30))))
    private val second = LayoutTree(
        listOf(
            window("Main", SCREEN, node(1, 0, 10), node(5, 1, 99), node(6, 1, 20), node(7, 6, 30)),
            window("Dialog", Rect(0, 0, 10, 10), node(1, 0, 40)),
        ),
    )

    @Test
    fun `FR-LAY-11 the selected node and collapsed rows follow their keys into a refreshed capture`() {
        val chosen = LayoutSelection().moveTo(first).select(NodeRef(0, 3)).toggle(NodeRef(0, 2))

        val moved = chosen.moveTo(second)

        assertEquals(NodeRef(0, 7), moved.selected)
        assertEquals(setOf(NodeRef(0, 6)), moved.collapsed)
        assertEquals(false, moved.lost)
        assertEquals(30, second.node(moved.selected!!)!!.key)
    }

    @Test
    fun `FR-LAY-11 a selected node that is gone is reported and the next pick clears the report`() {
        val gone = LayoutTree(listOf(window("Main", SCREEN, node(1, 0, 10))))
        val moved = LayoutSelection().moveTo(first).select(NodeRef(0, 3)).moveTo(gone)

        assertNull(moved.selected)
        assertTrue(moved.lost)
        assertTrue(moved.moveTo(first).lost, "still reported on the next refresh until something is picked")
        assertEquals(false, moved.select(NodeRef(0, 1)).lost)
    }

    @Test
    fun `FR-LAY-11 without keys from the SDK the selection is dropped quietly as before`() {
        val keyless = LayoutTree(listOf(window("Main", SCREEN, node(1, 0, LayoutNode.NO_KEY), node(2, 1, LayoutNode.NO_KEY))))
        val keylessAgain = LayoutTree(listOf(window("Main", SCREEN, node(1, 0, LayoutNode.NO_KEY), node(2, 1, LayoutNode.NO_KEY))))

        val moved = LayoutSelection().moveTo(keyless).select(NodeRef(0, 2)).moveTo(keylessAgain)

        assertNull(moved.selected)
        assertEquals(false, moved.lost)
    }

    @Test
    fun `NFR-REL-05 keys repeated within a capture are not followed`() {
        val broken = LayoutTree(listOf(window("Main", SCREEN, node(1, 0, 10), node(2, 1, 20), node(3, 1, 20))))

        assertNull(broken.refOf(20))
        assertEquals(LayoutNode.NO_KEY, broken.keyOf(NodeRef(0, 2)))
        assertEquals(NodeRef(0, 1), broken.refOf(10))
        assertNull(LayoutSelection().moveTo(first).select(NodeRef(0, 2)).moveTo(broken).selected)
    }

    @Test
    fun `FR-LAY-04 picking a node on the screenshot expands its ancestors`() {
        val collapsed = LayoutSelection().moveTo(first).toggle(NodeRef(0, 1)).toggle(NodeRef(0, 2))
        assertEquals(emptySet(), collapsed.reveal(NodeRef(0, 3)).collapsed)
    }
}
