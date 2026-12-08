package hyunh.artemis.sdk.internal.layout

import hyunh.artemis.core.Insets
import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.Rect
import hyunh.artemis.core.SemanticsAttributes
import hyunh.artemis.core.ViewAttributes
import hyunh.artemis.core.Visibility
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TreeAssemblerTest {
    private fun attrs(className: String, id: String? = null) =
        ViewAttributes(className, id, Insets.ZERO, null, Visibility.Visible, 1f, null)

    private fun view(
        className: String,
        bounds: Rect,
        children: List<RawView> = emptyList(),
        role: ViewRole = ViewRole.Plain,
        semantics: List<RawSemantics> = emptyList(),
    ) = RawView(bounds, attrs(className), role, children, semantics)

    private fun semantics(left: Int, top: Int, right: Int, bottom: Int, tag: String, vararg children: RawSemantics) =
        RawSemantics(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), { SemanticsAttributes(testTag = tag) }, children.toList())

    private fun List<LayoutNode>.byName(name: String) = single { it.name == name }

    private fun List<LayoutNode>.byTag(tag: String) = single { it.semantics?.testTag == tag }

    /** Whether parents come before children and every parent id is in the list. */
    private fun assertWellFormed(nodes: List<LayoutNode>) {
        val seen = mutableSetOf<Int>()
        for (node in nodes) {
            assertTrue(node.id != 0, "0 is not used as an id")
            assertTrue(node.parentId == LayoutNode.NO_PARENT || node.parentId in seen, "parent must come first: $node")
            assertTrue(seen.add(node.id), "duplicate id: ${node.id}")
        }
    }

    @Test
    fun `FR-LAY-05 the View tree becomes a flat list with parents first`() {
        val root = view(
            "com.android.internal.policy.DecorView", Rect(0, 0, 1080, 2400),
            listOf(
                view("android.widget.LinearLayout", Rect(0, 100, 1080, 2400), listOf(
                    view("android.widget.TextView", Rect(0, 100, 1080, 200)),
                    view("android.widget.Button", Rect(0, 200, 300, 300)),
                )),
            ),
        )

        val nodes = TreeAssembler().assemble(root)

        assertWellFormed(nodes)
        assertEquals(listOf("DecorView", "LinearLayout", "TextView", "Button"), nodes.map { it.name })
        assertEquals(LayoutNode.NO_PARENT, nodes.byName("DecorView").parentId)
        assertEquals(nodes.byName("LinearLayout").id, nodes.byName("Button").parentId)
        assertTrue(nodes.all { it.kind == NodeKind.View && it.view != null })
        assertEquals("android.widget.TextView", nodes.byName("TextView").view!!.className)
        assertEquals(Rect(0, 200, 300, 300), nodes.byName("Button").bounds)
    }

    @Test
    fun `FR-LAY-05 ids do not collide within a capture even when assembling several windows`() {
        val assembler = TreeAssembler()
        val first = assembler.assemble(view("A", Rect(0, 0, 10, 10), listOf(view("B", Rect(0, 0, 5, 5)))))
        val second = assembler.assemble(view("C", Rect(0, 0, 10, 10)))

        assertEquals(3, (first + second).map { it.id }.toSet().size)
        assertEquals(LayoutNode.NO_PARENT, second.single().parentId)
    }

    @Test
    fun `FR-LAY-08 NFR-COMPAT-05 Compose inside a View attaches its semantics nodes translated to screen coordinates`() {
        // The View drawing Compose is at (40, 600) on screen. Semantics coordinates are relative to that View.
        val composeView = view(
            "androidx.compose.ui.platform.AndroidComposeView", Rect(40, 600, 1000, 1100),
            role = ViewRole.ComposeRoot,
            semantics = listOf(semantics(0, 0, 960, 500, "root", semantics(10, 10, 200, 60, "button"))),
        )
        val root = view("android.widget.FrameLayout", Rect(0, 500, 1000, 1100), listOf(composeView))

        val nodes = TreeAssembler().assemble(root)

        assertWellFormed(nodes)
        val composeNode = nodes.byName("AndroidComposeView")
        assertEquals(composeNode.id, nodes.byTag("root").parentId)
        assertEquals(nodes.byTag("root").id, nodes.byTag("button").parentId)
        assertEquals(Rect(50, 610, 240, 660), nodes.byTag("button").bounds)
        assertEquals(NodeKind.Compose, nodes.byTag("button").kind)
        assertEquals(TreeAssembler.COMPOSE_NODE_NAME, nodes.byTag("button").name)
    }

    @Test
    fun `FR-LAY-08 a Compose node with a role uses the role as its name`() {
        val composeView = view(
            "AndroidComposeView", Rect(0, 0, 100, 100), role = ViewRole.ComposeRoot,
            semantics = listOf(RawSemantics(0f, 0f, 100f, 100f, { SemanticsAttributes(role = "Button") })),
        )

        val nodes = TreeAssembler().assemble(composeView)

        assertEquals("Button", nodes.last().name)
    }

    @Test
    fun `NFR-COMPAT-05 a View inside Compose attaches under the smallest enclosing semantics node and the intermediate container is dropped`() {
        val embedded = view("android.widget.TextView", Rect(20, 220, 180, 280), listOf(view("Inner", Rect(20, 220, 50, 250))))
        val outside = view("android.widget.ImageView", Rect(900, 900, 1000, 1000))
        val composeView = view(
            "AndroidComposeView", Rect(0, 0, 1000, 1000), role = ViewRole.ComposeRoot,
            semantics = listOf(
                semantics(
                    0, 0, 500, 500, "root",
                    semantics(0, 200, 500, 300, "row", semantics(10, 210, 190, 290, "card")),
                    semantics(0, 0, 500, 100, "header"),
                ),
            ),
            children = listOf(view("androidx.compose.ui.platform.AndroidViewsHandler", Rect(0, 0, 1000, 1000), listOf(embedded, outside), role = ViewRole.InteropContainer)),
        )

        val nodes = TreeAssembler().assemble(composeView)

        assertWellFormed(nodes)
        assertTrue(nodes.none { it.name == "AndroidViewsHandler" })
        assertEquals(nodes.byTag("card").id, nodes.byName("TextView").parentId)
        assertEquals(nodes.byName("TextView").id, nodes.byName("Inner").parentId)
        // Without an enclosing semantics node, it goes under the View drawing Compose.
        assertEquals(nodes.byName("AndroidComposeView").id, nodes.byName("ImageView").parentId)
    }

    @Test
    fun `NFR-COMPAT-05 other child Views of the View drawing Compose attach as they are`() {
        val composeView = view(
            "AndroidComposeView", Rect(0, 0, 100, 100), role = ViewRole.ComposeRoot,
            children = listOf(view("SomethingElse", Rect(0, 0, 10, 10))),
        )

        val nodes = TreeAssembler().assemble(composeView)

        assertEquals(nodes.byName("AndroidComposeView").id, nodes.byName("SomethingElse").parentId)
    }

    @Test
    fun `FR-LAY-11 View and Compose nodes carry the keys taken from the screen`() {
        val button = RawSemantics(0f, 0f, 10f, 10f, { SemanticsAttributes(testTag = "button") }, key = semanticsNodeKey(2, 7))
        val composeRoot = RawSemantics(0f, 0f, 100f, 100f, { SemanticsAttributes(testTag = "root") }, listOf(button), key = semanticsNodeKey(2, 1))
        val compose = RawView(Rect(0, 0, 100, 100), attrs("androidx.compose.ui.platform.AndroidComposeView"), ViewRole.ComposeRoot, semantics = listOf(composeRoot), key = viewNodeKey(2))
        val decor = RawView(Rect(0, 0, 100, 100), attrs("com.android.internal.policy.DecorView"), children = listOf(compose), key = viewNodeKey(1))

        val nodes = TreeAssembler().assemble(decor)

        assertEquals(viewNodeKey(1), nodes.byName("DecorView").key)
        assertEquals(viewNodeKey(2), nodes.byName("AndroidComposeView").key)
        assertEquals(semanticsNodeKey(2, 1), nodes.byTag("root").key)
        assertEquals(semanticsNodeKey(2, 7), nodes.byTag("button").key)
    }
}
