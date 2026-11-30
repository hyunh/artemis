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

    /** 부모가 자식보다 먼저 나오고, 부모 id가 모두 목록 안에 있는지. */
    private fun assertWellFormed(nodes: List<LayoutNode>) {
        val seen = mutableSetOf<Int>()
        for (node in nodes) {
            assertTrue(node.id != 0, "0은 id로 쓰지 않는다")
            assertTrue(node.parentId == LayoutNode.NO_PARENT || node.parentId in seen, "부모가 먼저 나와야 한다: $node")
            assertTrue(seen.add(node.id), "id가 겹친다: ${node.id}")
        }
    }

    @Test
    fun `FR-LAY-05 View 트리를 부모가 먼저 나오는 평평한 목록으로 만든다`() {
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
    fun `FR-LAY-05 여러 창을 조립해도 캡처 안에서 id가 겹치지 않는다`() {
        val assembler = TreeAssembler()
        val first = assembler.assemble(view("A", Rect(0, 0, 10, 10), listOf(view("B", Rect(0, 0, 5, 5)))))
        val second = assembler.assemble(view("C", Rect(0, 0, 10, 10)))

        assertEquals(3, (first + second).map { it.id }.toSet().size)
        assertEquals(LayoutNode.NO_PARENT, second.single().parentId)
    }

    @Test
    fun `FR-LAY-08 NFR-COMPAT-05 View 안의 Compose는 semantics 노드를 화면 좌표로 옮겨 붙인다`() {
        // Compose를 그리는 View가 화면의 (40, 600)에 있다. semantics 좌표는 그 View 기준이다.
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
    fun `FR-LAY-08 역할이 있는 Compose 노드는 역할을 이름으로 쓴다`() {
        val composeView = view(
            "AndroidComposeView", Rect(0, 0, 100, 100), role = ViewRole.ComposeRoot,
            semantics = listOf(RawSemantics(0f, 0f, 100f, 100f, { SemanticsAttributes(role = "Button") })),
        )

        val nodes = TreeAssembler().assemble(composeView)

        assertEquals("Button", nodes.last().name)
    }

    @Test
    fun `NFR-COMPAT-05 Compose 안의 View는 감싸는 가장 작은 semantics 노드 아래에 붙고 중간 컨테이너는 빠진다`() {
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
        // 감싸는 semantics 노드가 없으면 Compose를 그리는 View 아래에 둔다.
        assertEquals(nodes.byName("AndroidComposeView").id, nodes.byName("ImageView").parentId)
    }

    @Test
    fun `NFR-COMPAT-05 Compose를 그리는 View의 다른 자식 View는 그대로 붙는다`() {
        val composeView = view(
            "AndroidComposeView", Rect(0, 0, 100, 100), role = ViewRole.ComposeRoot,
            children = listOf(view("SomethingElse", Rect(0, 0, 10, 10))),
        )

        val nodes = TreeAssembler().assemble(composeView)

        assertEquals(nodes.byName("AndroidComposeView").id, nodes.byName("SomethingElse").parentId)
    }
}
