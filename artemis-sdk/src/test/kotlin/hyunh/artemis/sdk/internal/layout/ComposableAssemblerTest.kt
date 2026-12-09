package hyunh.artemis.sdk.internal.layout

import hyunh.artemis.core.CompositionStatus
import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.Rect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class ComposableAssemblerTest {
    /** The root layout of the Compose View. */
    private val root = Any()

    /** The window's other nodes: the Compose View (number 5) and two semantics nodes (ids 7 and 8). */
    private val windowNodes = listOf(
        LayoutNode(1, LayoutNode.NO_PARENT, NodeKind.View, "AndroidComposeView", Rect(0, 100, 1080, 2400), key = viewNodeKey(5)),
        LayoutNode(2, 1, NodeKind.Compose, "Node", Rect(0, 100, 100, 150), key = semanticsNodeKey(5, 7)),
        LayoutNode(3, 2, NodeKind.Compose, "Node", Rect(0, 100, 100, 120), key = semanticsNodeKey(5, 8)),
    )

    /** The Compose View at (0, 100) on screen. */
    private val roots = listOf(ComposeRoot(number = 5, screenLeft = 0, screenTop = 100))

    private class Composition {
        private val builder = RawCompositionBuilder()
        private var nextKey = 100

        fun group(parent: Int, info: String?, layout: RawLayout? = null, key: Int = nextKey++): Int =
            builder.add(parent, key, info).also { if (layout != null) builder.setLayout(it, layout) }

        fun build(placedIn: Any?, isMain: Boolean = true) = builder.build(root = 0, placedIn = placedIn, isMain = isMain)
    }

    private fun layout(left: Int, top: Int, right: Int, bottom: Int, semanticsId: Int, placed: Boolean = true, parent: Any? = root) =
        RawLayout(Any(), parent, left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), placed, semanticsId)

    private val column = layout(0, 0, 100, 50, semanticsId = 7)
    private val text1 = layout(0, 0, 100, 20, semanticsId = 8, parent = column.ref)
    private val text2 = layout(0, 20, 100, 40, semanticsId = 99, parent = column.ref)

    /**
     * ```
     * setContent { Greeting() }            // Main.kt:11
     * fun Greeting() {
     *     remember { … }                   // Main.kt:21
     *     Column {                         // Main.kt:22 → Layout (Column.kt:88) → ReusableComposeNode (Layout.kt:82)
     *         Text()                       // Main.kt:31
     *         if (…) Text()                // Main.kt:113
     *     }
     * }
     * ```
     */
    private fun mainComposition(): RawComposition = Composition().run {
        val content = group(-1, "C10@100L20:Main.kt#p3hoab")
        val greeting = group(content, "C(Greeting)20@200L5,21@300L5:Main.kt#p3hoab")
        group(greeting, "CC(remember):Main.kt#9igjgp")
        val column = group(greeting, "CC(Column)N(modifier,content)87@1L1:Column.kt#2w3rfo")
        val layout = group(column, "CC(Layout)N(content)81@1L1:Layout.kt#80mrfh")
        val node = group(layout, "CC(ReusableComposeNode)N(factory):Composables.kt#9igjgp", this@ComposableAssemblerTest.column)
        val invoke = group(node, "C89@1L1:Column.kt#2w3rfo")
        val lambda = group(invoke, "C30@1L1,31@2L2:Main.kt#p3hoab")
        group(lambda, "C(Text)N(text):Text.kt#2vulpb", text1)
        val branch = group(lambda, "112@1L1")
        group(branch, "C(Text)N(text):Text.kt#2vulpb", text2)
        build(placedIn = root)
    }

    private fun assemble(vararg compositions: RawComposition, budget: NodeBudget = NodeBudget(MAX_COMPOSABLES)): List<LayoutNode> {
        var id = windowNodes.maxOf { it.id }
        return ComposableAssembler(SourceInfoCache(), budget) { ++id }.assemble(windowNodes, roots, compositions.toList())
    }

    private fun List<LayoutNode>.named(name: String) = filter { it.name == name }

    @Test
    fun `FR-LAY-07 named calls with a layout become nodes with their call site, and the rest is left out`() {
        val nodes = assemble(mainComposition())

        assertEquals(listOf("Greeting", "Column", "Layout", "ReusableComposeNode", "Text", "Text"), nodes.map { it.name })
        assertTrue(nodes.all { it.kind == NodeKind.Composable })
        fun site(node: LayoutNode) = "${node.composable?.file}:${node.composable?.line}"
        assertEquals(
            listOf("Main.kt:11", "Main.kt:22", "Column.kt:88", "Layout.kt:82", "Main.kt:31", "Main.kt:113"),
            nodes.map(::site),
        )
        // The ids continue those of the window's other nodes.
        assertEquals((4..9).toList(), nodes.map { it.id })
    }

    @Test
    fun `FR-LAY-07 calls made inside a Compose library are marked as library calls`() {
        val nodes = assemble(mainComposition())

        assertEquals(listOf(false, false, true, true, false, false), nodes.map { it.composable!!.library })
    }

    @Test
    fun `FR-LAY-07 nodes nest under the nearest node above, and the composition under the View drawing Compose`() {
        val nodes = assemble(mainComposition())
        val byName = { name: String -> nodes.named(name).first() }

        assertEquals(1, byName("Greeting").parentId)
        assertEquals(byName("Greeting").id, byName("Column").parentId)
        assertEquals(byName("Layout").id, byName("ReusableComposeNode").parentId)
        // Through the content lambda groups, which are not nodes.
        assertEquals(listOf(byName("ReusableComposeNode").id), nodes.named("Text").map { it.parentId }.distinct())
    }

    @Test
    fun `FR-LAY-07 FR-LAY-08 a node covers its own layout or the topmost ones below it and links to their semantics node`() {
        val nodes = assemble(mainComposition())

        // Moved to the screen by the Compose View's position (0, 100).
        assertEquals(Rect(0, 100, 100, 150), nodes.named("Greeting").single().bounds)
        assertEquals(Rect(0, 100, 100, 150), nodes.named("Column").single().bounds)
        assertEquals(listOf(Rect(0, 100, 100, 120), Rect(0, 120, 100, 140)), nodes.named("Text").map { it.bounds })
        // Greeting and Column draw the Column layout, whose semantics node is 2. The second Text's layout has no
        // semantics node in the capture.
        assertEquals(listOf(2, 2, 2, 2, 3, 0), nodes.map { it.composable!!.semanticsNodeId })
    }

    @Test
    fun `FR-LAY-07 calls whose layouts are not placed, or that hold no layout, are left out`() {
        val unplaced = Composition().run {
            val content = group(-1, "C1@1L1,2@2L2:Main.kt#p3hoab")
            group(content, "C(Visible)N:Main.kt#p3hoab", layout(0, 0, 10, 10, 1))
            val prefetched = layout(0, 0, 10, 10, 2, placed = false)
            val hidden = group(content, "C(Prefetched)N:Main.kt#p3hoab", prefetched)
            group(hidden, "C(Inside)N:Main.kt#p3hoab", layout(0, 0, 5, 5, 3, parent = prefetched.ref))
            build(placedIn = root)
        }

        assertEquals(listOf("Visible"), assemble(unplaced).map { it.name })
    }

    @Test
    fun `FR-LAY-07 the virtual layout of each content of a multi-content Layout does not hide what it holds`() {
        // FlowRow { Button() }: FlowRow's layout, a virtual layout for its content (never placed), then the Button's
        // layout, placed directly in FlowRow's.
        val flowRow = layout(0, 0, 100, 50, semanticsId = 1)
        val virtual = layout(0, 0, 0, 0, semanticsId = 2, placed = false, parent = root)
        val button = layout(0, 0, 40, 20, semanticsId = 3, parent = flowRow.ref)
        val composition = Composition().run {
            val content = group(-1, "C1@1L1:Main.kt#p3hoab")
            val row = group(content, "C(FlowRow)5@1L1:Main.kt#p3hoab", flowRow)
            val slot = group(row, null, virtual)
            group(slot, "C(Button)N:Main.kt#p3hoab", button)
            build(placedIn = root)
        }

        val nodes = assemble(composition)

        assertEquals(listOf("FlowRow", "Button"), nodes.map { it.name })
        assertEquals(nodes[0].id, nodes[1].parentId)
        assertEquals(Rect(0, 100, 40, 120), nodes[1].bounds)
    }

    @Test
    fun `FR-LAY-07 a subcomposition goes under the node of the layout it is placed in`() {
        val item = Composition().run {
            val content = group(-1, "C40@1L1:Main.kt#p3hoab")
            group(content, "C(Row)N(content):Row.kt#2w3rfo", layout(0, 50, 100, 60, semanticsId = 30, parent = column.ref))
            build(placedIn = column.ref, isMain = false)
        }

        // Listed first: the parent composition must still be laid out first.
        val nodes = assemble(item, mainComposition())

        val row = nodes.named("Row").single()
        assertEquals(nodes.named("ReusableComposeNode").single().id, row.parentId)
        assertEquals("Main.kt:41", "${row.composable?.file}:${row.composable?.line}")
        assertTrue(nodes.indexOf(row) > nodes.indexOfFirst { it.id == row.parentId }, "parents come first")
    }

    @Test
    fun `FR-LAY-07 FR-LAY-11 keys stay the same across captures and differ between nodes`() {
        val first = assemble(mainComposition())
        val second = assemble(mainComposition())

        assertEquals(first.map { it.key }, second.map { it.key })
        assertEquals(first.size, first.map { it.key }.toSet().size)
        assertTrue(first.all { it.key < 0 }, "bit 63 is set, so keys never collide with View or semantics keys")
    }

    @Test
    fun `FR-LAY-11 repeated calls with the same group key keep their keys when one is added after them`() {
        fun list(count: Int) = Composition().run {
            val content = group(-1, "C*5@1L1:Main.kt#p3hoab", key = 1)
            repeat(count) { group(content, "C(Item)N:Main.kt#p3hoab", layout(0, it * 10, 10, it * 10 + 10, it), key = 2) }
            build(placedIn = root)
        }

        val three = assemble(list(3)).map { it.key }
        val four = assemble(list(4)).map { it.key }

        assertEquals(three, four.take(3))
        assertNotEquals(four[2], four[3])
    }

    @Test
    fun `FR-LAY-07 the node limit cuts later nodes and is reported`() {
        val budget = NodeBudget(2)

        val nodes = assemble(mainComposition(), budget = budget)

        assertEquals(listOf("Greeting", "Column"), nodes.map { it.name })
        assertTrue(budget.exhausted)
    }

    @Test
    fun `FR-LAY-07 the capture status follows which Compose Views on screen were recorded`() {
        assertEquals(CompositionStatus.NoCompose, compositionStatus(recording = true, composeViews = 0, recorded = 0))
        assertEquals(CompositionStatus.Off, compositionStatus(recording = false, composeViews = 2, recorded = 2))
        assertEquals(CompositionStatus.Recorded, compositionStatus(recording = true, composeViews = 2, recorded = 2))
        assertEquals(CompositionStatus.Partial, compositionStatus(recording = true, composeViews = 2, recorded = 1))
        assertEquals(CompositionStatus.NotRecorded, compositionStatus(recording = true, composeViews = 2, recorded = 0))
    }
}
