package hyunh.artemis.host.layout

import hyunh.artemis.core.ComposableAttributes
import hyunh.artemis.core.CompositionStatus
import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.Rect
import hyunh.artemis.core.SemanticsAttributes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LayoutViewTest {
    private val decoder = ScreenshotDecoder { _, _ -> null }

    private fun composable(id: Int, parentId: Int, name: String, bounds: Rect, library: Boolean = false, semanticsNode: Int = 0) =
        LayoutNode(
            id, parentId, NodeKind.Composable, name, bounds, key = Long.MIN_VALUE or id.toLong(),
            composable = ComposableAttributes("Main.kt", id, library, semanticsNode),
        )

    private fun keyed(node: LayoutNode) = node.copy(key = node.id.toLong())

    /**
     * Two Compose Views: 2 was recorded (semantics 3, 4 and a View 5 inside Compose under 4), 6 was not (semantics 7).
     *
     * Composables of 2: Screen (user) > Column (library) > Text (user, draws 4) and Box (user) around View 5.
     */
    private fun snapshot(): LayoutSnapshot {
        val nodes = listOf(
            view(1, 0, SCREEN, "DecorView"),
            view(2, 1, Rect(0, 0, 1080, 1200), "AndroidComposeView"),
            compose(3, 2, Rect(0, 0, 1080, 1200)),
            compose(4, 3, Rect(0, 0, 500, 100), SemanticsAttributes(text = listOf("Hello"))),
            view(5, 4, Rect(0, 200, 400, 400), "WebView"),
            view(6, 1, Rect(0, 1200, 1080, 2400), "AndroidComposeView"),
            compose(7, 6, Rect(0, 1200, 1080, 2400)),
        ).map(::keyed)
        val composables = listOf(
            composable(10, 2, "Screen", Rect(0, 0, 1080, 1200)),
            composable(11, 10, "Column", Rect(0, 0, 1080, 1200), library = true),
            composable(12, 11, "Text", Rect(0, 0, 500, 100), semanticsNode = 4),
            composable(13, 11, "Box", Rect(0, 150, 500, 450)),
            composable(14, 13, "AndroidView", Rect(0, 200, 400, 400), library = true),
        )
        val capture = capture(1, window("Main", SCREEN, *nodes.toTypedArray()).copy(composables = composables))
            .copy(composition = CompositionStatus.Partial)
        return LayoutSnapshot.of(capture, decoder)
    }

    private fun LayoutView.names(): Map<String, String?> {
        val window = tree.windows.single()
        return window.nodes.associate { node -> node.name + node.id to window.parentOf(node.id)?.let { window.node(it) }?.let { it.name + it.id } }
    }

    @Test
    fun `FR-LAY-07 a recorded Compose View shows its Composables instead of its semantics nodes`() {
        val view = LayoutView(snapshot(), TreeMode.Composables, showLibrary = true)

        val parents = view.names()
        assertEquals("AndroidComposeView2", parents["Screen10"])
        assertEquals("Column11", parents["Text12"])
        assertFalse("Node3" in parents, "semantics nodes of the recorded View are replaced")
        assertFalse("Node4" in parents)
        // The other Compose View was not recorded and keeps its semantics tree.
        assertEquals("AndroidComposeView6", parents["Node7"])
        assertTrue(view.hasComposables)
    }

    @Test
    fun `FR-LAY-07 a View inside Compose moves under the smallest Composable enclosing it`() {
        assertEquals("AndroidView14", LayoutView(snapshot(), TreeMode.Composables, showLibrary = true).names()["WebView5"])
        // With library Composables hidden, the smallest shown one.
        assertEquals("Box13", LayoutView(snapshot(), TreeMode.Composables, showLibrary = false).names()["WebView5"])
    }

    @Test
    fun `FR-LAY-07 hidden library Composables give their place to their children`() {
        val parents = LayoutView(snapshot(), TreeMode.Composables, showLibrary = false).names()

        assertFalse("Column11" in parents)
        assertEquals("Screen10", parents["Text12"])
        assertEquals("Screen10", parents["Box13"])
    }

    @Test
    fun `FR-LAY-08 the semantics mode is the tree as sent, and a Composable reaches its semantics node`() {
        val snapshot = snapshot()
        val semantics = LayoutView(snapshot, TreeMode.Semantics, showLibrary = false)
        assertTrue(semantics.tree === snapshot.tree)

        val view = LayoutView(snapshot, TreeMode.Composables, showLibrary = false)
        val text = snapshot.capture.windows.single().composables.single { it.name == "Text" }
        assertEquals(listOf("Hello"), view.linkedSemantics(0, text)?.semantics?.text)
        assertNull(view.linkedSemantics(0, snapshot.capture.windows.single().composables.first()))
    }

    @Test
    fun `FR-LAY-11 a selection moves to the same element when the tree is shown another way`() {
        val snapshot = snapshot()
        val composables = LayoutView(snapshot, TreeMode.Composables, showLibrary = true)
        val hidden = LayoutView(snapshot, TreeMode.Composables, showLibrary = false)
        val semantics = LayoutView(snapshot, TreeMode.Semantics, showLibrary = true)
        val text = Long.MIN_VALUE or 12
        val column = Long.MIN_VALUE or 11
        val screen = Long.MIN_VALUE or 10

        // A Composable to the semantics node it draws, and back to the deepest Composable drawing it.
        assertEquals(4L, semantics.redirect(text))
        assertEquals(text, composables.redirect(4L))
        // A hidden library Composable to the nearest shown one above it.
        assertEquals(screen, hidden.redirect(column))
        // A Composable without a semantics node above it goes to the View drawing its composition.
        assertEquals(2L, semantics.redirect(screen))

        val selected = LayoutSelection(composables.tree).select(composables.tree.refOf(text))
        val moved = selected.moveTo(semantics.tree, semantics::redirect)
        assertEquals(semantics.tree.refOf(4L), moved.selected)
        assertFalse(moved.lost, "the element is still on screen")
    }

    @Test
    fun `FR-LAY-07 a capture without Composables looks the same in both modes`() {
        val capture = capture(1, window("Main", SCREEN, keyed(view(1, 0, SCREEN)), keyed(compose(2, 1, SCREEN))))
        val snapshot = LayoutSnapshot.of(capture, decoder)

        val view = LayoutView(snapshot, TreeMode.Composables, showLibrary = false)

        assertFalse(view.hasComposables)
        assertTrue(view.tree === snapshot.tree)
    }
}
