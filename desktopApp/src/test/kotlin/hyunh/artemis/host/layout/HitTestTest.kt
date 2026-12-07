package hyunh.artemis.host.layout

import hyunh.artemis.core.Rect
import hyunh.artemis.core.Visibility
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HitTestTest {
    private val root = view(1, 0, SCREEN)
    private val card = view(2, 1, Rect(100, 100, 900, 900))
    private val button = view(3, 2, Rect(200, 200, 400, 300))
    private val dot = view(4, 2, Rect(500, 500, 501, 501)) // 1×1
    private val badge = view(5, 1, Rect(350, 250, 450, 350)) // sibling drawn after card; covers part of button

    private val tree = LayoutTree(listOf(window("Main", SCREEN, root, card, button, dot, badge)))

    @Test
    fun `FR-LAY-04 picks the innermost node at the tapped point first`() {
        assertEquals(listOf(3, 2, 1), tree.nodesAt(250, 250).map { it.id })
    }

    @Test
    fun `FR-LAY-04 SMP-LAY-05 where nodes overlap the one drawn on top comes before deeper nodes beneath it`() {
        assertEquals(listOf(5, 3, 2, 1), tree.nodesAt(380, 280).map { it.id })

        // Tapping a FAB (depth 1) floating over a list item (depth 4) picks the FAB.
        val withFab = LayoutTree(
            listOf(
                window(
                    "Main",
                    SCREEN,
                    view(1, 0, SCREEN),
                    view(2, 1, SCREEN, name = "RecyclerView"),
                    view(3, 2, Rect(0, 1800, 1080, 2400)),
                    view(4, 3, Rect(0, 1800, 1080, 2400)),
                    view(5, 4, Rect(0, 1800, 1080, 2400), name = "TextView"),
                    view(6, 1, Rect(880, 2200, 1040, 2360), name = "FloatingActionButton"),
                ),
            ),
        )
        assertEquals(listOf(6, 5, 4, 3, 2, 1), withFab.nodesAt(900, 2300).map { it.id })
    }

    @Test
    fun `FR-LAY-04 SMP-LAY-05 a 1-pixel node can be picked`() {
        assertEquals(NodeRef(0, 4), tree.nodesAt(500, 500).first())
        assertEquals(listOf(2, 1), tree.nodesAt(501, 501).map { it.id })
    }

    @Test
    fun `FR-LAY-04 SMP-LAY-05 a child scrolled outside its parent is not picked`() {
        val scrolled = LayoutTree(
            listOf(
                window(
                    "Main",
                    SCREEN,
                    view(1, 0, SCREEN),
                    view(2, 1, Rect(0, 0, 1080, 150), name = "Toolbar"),
                    view(3, 1, Rect(0, 150, 1080, 2400), name = "ScrollView"),
                    view(4, 3, Rect(0, -200, 1080, 300), name = "Header"), // scrolled up, extending under the toolbar
                ),
            ),
        )
        assertEquals(listOf(2, 1), scrolled.nodesAt(500, 100).map { it.id })
        assertEquals(listOf(4, 3, 1), scrolled.nodesAt(500, 200).map { it.id })
    }

    @Test
    fun `FR-LAY-04 SMP-LAY-05 tapping the same nodes again moves to the next candidate and wraps around to the first`() {
        var pick = PointPick.next(tree.nodesAt(380, 280), null)
        val picked = mutableListOf(pick.selected?.id)
        repeat(4) {
            pick = PointPick.next(tree.nodesAt(380, 280), pick)
            picked += pick.selected?.id
        }
        assertEquals(listOf<Int?>(5, 3, 2, 1, 5), picked)

        // Tapping over different nodes starts again from the top.
        assertEquals(3, PointPick.next(tree.nodesAt(250, 250), pick).selected?.id)
    }

    @Test
    fun `FR-LAY-04 an upper window comes before a lower window`() {
        val dialog = window("Dialog", Rect(200, 200, 800, 800), view(1, 0, Rect(200, 200, 800, 800)))
        val layered = LayoutTree(listOf(window("Main", SCREEN, root, card, button), dialog))
        assertEquals(listOf(NodeRef(1, 1), NodeRef(0, 3), NodeRef(0, 2), NodeRef(0, 1)), layered.nodesAt(250, 250))
        assertEquals(listOf(NodeRef(0, 2), NodeRef(0, 1)), layered.nodesAt(150, 150))
    }

    @Test
    fun `FR-LAY-04 a node outside its window is not picked`() {
        val dialog = window("Dialog", Rect(200, 200, 800, 800), view(1, 0, Rect(0, 0, 1000, 1000)))
        assertEquals(emptyList(), LayoutTree(listOf(dialog)).nodesAt(100, 100))
    }

    @Test
    fun `FR-LAY-04 invisible nodes and their descendants are not picked`() {
        val hidden = LayoutTree(
            listOf(
                window(
                    "Main",
                    SCREEN,
                    root,
                    view(2, 1, Rect(100, 100, 900, 900), visibility = Visibility.Invisible),
                    view(3, 2, Rect(200, 200, 400, 300)),
                    view(4, 1, Rect(100, 100, 900, 900), visibility = Visibility.Gone),
                ),
            ),
        )
        assertEquals(listOf(1), hidden.nodesAt(250, 250).map { it.id })
    }

    @Test
    fun `NFR-REL-05 orphan and cyclic nodes can be picked and coordinates outside windows pick nothing`() {
        val messy = LayoutTree(listOf(window("Main", SCREEN, view(1, 99, SCREEN), view(2, 3, SCREEN), view(3, 2, SCREEN))))
        assertEquals(listOf(3, 2, 1), messy.nodesAt(10, 10).map { it.id })

        assertEquals(emptyList(), tree.nodesAt(-5, 10))
        assertEquals(emptyList(), tree.nodesAt(Int.MAX_VALUE, Int.MIN_VALUE))
        assertNull(PointPick.next(emptyList(), PointPick.next(emptyList(), null)).selected)
    }
}
