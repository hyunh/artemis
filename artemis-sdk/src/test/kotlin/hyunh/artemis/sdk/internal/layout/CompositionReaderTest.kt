package hyunh.artemis.sdk.internal.layout

import androidx.compose.runtime.tooling.CompositionData
import androidx.compose.runtime.tooling.CompositionGroup
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Walks fake compositions that behave like Compose's slot table: iterators remember the table version they were made at
 * and throw [ConcurrentModificationException] once it changes.
 */
class CompositionReaderTest {
    /** A layout node of the fake. [parent] is another layout or the root. */
    private class FakeLayout(val parent: Any?, val top: Float = 0f)

    private class Table : CompositionData {
        var version = 0
        val roots = mutableListOf<Group>()

        fun iterate(groups: List<Group>): Iterator<CompositionGroup> = object : Iterator<CompositionGroup> {
            private val at = version
            private var index = 0

            override fun hasNext() = index < groups.size

            override fun next(): CompositionGroup {
                if (version != at) throw ConcurrentModificationException()
                return groups[index++]
            }
        }

        override val compositionGroups: Iterable<CompositionGroup> get() = Iterable { iterate(roots) }

        override val isEmpty: Boolean get() = roots.isEmpty()

        fun group(key: Any, sourceInfo: String?, node: Any? = null, vararg children: Group) =
            Group(this, key, sourceInfo, node, children.toMutableList())
    }

    private class Group(
        private val table: Table,
        override val key: Any,
        override val sourceInfo: String?,
        override val node: Any?,
        val children: MutableList<Group>,
    ) : CompositionGroup {
        override val compositionGroups: Iterable<CompositionGroup> get() = Iterable { table.iterate(children) }

        override val data: Iterable<Any?> get() = emptyList()

        override val isEmpty: Boolean get() = children.isEmpty()

        override val identity: Any get() = throw AssertionError("identity writes an anchor into the slot table and must not be read")
    }

    private val root = Any()

    private val layouts = object : LayoutReader {
        var reads = 0

        override fun read(node: Any): RawLayout? {
            val layout = node as? FakeLayout ?: return null
            reads++
            return RawLayout(layout, layout.parent, 0f, layout.top, 10f, layout.top + 10f, placed = true, semanticsId = reads)
        }

        override fun rootOf(layout: RawLayout): Any? {
            var current: Any? = layout.ref
            while (current is FakeLayout) current = current.parent
            return current
        }
    }

    /** Index of [root] among the Compose Views on screen. */
    private val onScreen: (Any?) -> Int = { if (it === root) 0 else -1 }

    private val noPause = Checkpoint { }

    /** `Content { Column { Text; Text } }` with layouts for Column and the Texts. */
    private fun sample(table: Table): Table {
        val column = FakeLayout(root)
        table.roots += table.group(
            1, "C(Content)", null,
            table.group(
                2, "CC(Column)", column,
                table.group(3, "C(Text)", FakeLayout(column)),
                table.group("item", "C(Text)", FakeLayout(column, top = 10f)),
            ),
            table.group(4, "CC(remember)"),
        )
        return table
    }

    private fun readNow(data: CompositionData, reader: CompositionReader = CompositionReader(layouts)): CompositionRead {
        val work = SlicedWork(Long.MAX_VALUE) { reader.read(data, this, onScreen) }
        assertTrue(work.step(), "finishes in one slice")
        return work.result()
    }

    @Test
    fun `FR-LAY-07 groups are copied top-down with their parent, key, source information and layout`() {
        val read = assertIs<CompositionRead.Done>(readNow(sample(Table())))
        val composition = read.composition

        assertContentEquals(intArrayOf(-1, 0, 1, 1, 0), composition.parents)
        assertEquals(listOf("C(Content)", "CC(Column)", "C(Text)", "C(Text)", "CC(remember)"), composition.sourceInfo.toList())
        assertEquals(listOf(1, 2, 3, "item".hashCode(), 4), composition.keys.toList())
        assertContentEquals(intArrayOf(-1, 0, 1, 2, -1), composition.layoutOf)
        assertEquals(0, composition.root)
        assertSame(root, composition.placedIn)
        assertTrue(composition.isMain)
    }

    @Test
    fun `FR-LAY-07 a subcomposition placed in another layout is not the main composition`() {
        val table = Table()
        val host = FakeLayout(root)
        table.roots += table.group(1, "C(Item)", FakeLayout(host))

        val composition = assertIs<CompositionRead.Done>(readNow(table)).composition

        assertSame(host, composition.placedIn)
        assertTrue(!composition.isMain)
    }

    @Test
    fun `NFR-PERF-03 the walk pauses between groups and gives the same result over many slices`() {
        val whole = assertIs<CompositionRead.Done>(readNow(sample(Table()))).composition
        var now = 0L
        val reader = CompositionReader(layouts)
        val work = SlicedWork(sliceNanos = 2, clock = { now++ }) { reader.read(sample(Table()), this, onScreen) }

        var slices = 0
        while (!work.step()) slices++

        assertTrue(slices >= 2, "paused $slices times")
        val sliced = assertIs<CompositionRead.Done>(work.result()).composition
        assertContentEquals(whole.parents, sliced.parents)
        assertContentEquals(whole.keys, sliced.keys)
        assertEquals(0, reader.retries)
    }

    @Test
    fun `FR-LAY-07 a composition that changed between slices is read again from the start`() {
        val table = sample(Table())
        var now = 0L
        val reader = CompositionReader(layouts)
        val work = SlicedWork(sliceNanos = 3, clock = { now++ }) { reader.read(table, this, onScreen) }

        assertTrue(!work.step(), "pauses mid-walk")
        // The app recomposes between slices: a group is added and the version changes.
        table.roots += table.group(9, "C(Added)")
        table.version++
        while (!work.step()) Unit

        val composition = assertIs<CompositionRead.Done>(work.result()).composition
        assertEquals("C(Added)", composition.sourceInfo.last())
        assertEquals(1, reader.retries)
    }

    @Test
    fun `FR-LAY-07 a composition that keeps changing is dropped after the retries and reported as changing`() {
        val table = sample(Table())
        var now = 0L
        val reader = CompositionReader(layouts)
        val work = SlicedWork(sliceNanos = 2, clock = { now++ }) { reader.read(table, this, onScreen) }

        var steps = 0
        while (!work.step()) {
            table.version++ // recomposes every frame
            steps++
            check(steps < 1000)
        }

        val dropped = assertIs<CompositionRead.Dropped>(work.result())
        assertTrue(dropped.changing)
        assertEquals(CompositionReader.MAX_RETRIES, reader.retries)
    }

    @Test
    fun `NFR-REL-01 a group that throws for another reason is retried and then reported as a failure`() {
        val table = Table()
        table.roots += table.group(1, "C(Broken)", FakeLayout(root))
        val broken = object : LayoutReader by layouts {
            override fun read(node: Any): RawLayout? = throw IllegalStateException("broken node")
        }

        val dropped = assertIs<CompositionRead.Dropped>(readNow(table, CompositionReader(broken)))

        assertTrue(!dropped.changing)
        assertIs<IllegalStateException>(dropped.error)
    }

    @Test
    fun `FR-LAY-07 a composition drawn in a View that is not on screen is abandoned at its first layout`() {
        val table = Table()
        val elsewhere = Any()
        val first = FakeLayout(elsewhere)
        table.roots += table.group(1, "C(Other)", first, *Array(50) { table.group(it + 10, "C(Child)", FakeLayout(first)) })
        val reader = CompositionReader(layouts)

        assertEquals(CompositionRead.Nothing, readNow(table, reader))
        assertEquals(1, reader.groupsRead)
    }

    @Test
    fun `FR-LAY-07 a composition without layouts gives nothing`() {
        val table = Table()
        table.roots += table.group(1, "C(Effects)", null, table.group(2, "CC(remember)"))

        assertEquals(CompositionRead.Nothing, readNow(table))
    }

    @Test
    fun `NFR-PERF-03 the limit on groups stops the walk`() {
        val reader = CompositionReader(layouts, groupBudget = 3)

        assertEquals(CompositionRead.TooLarge, readNow(sample(Table()), reader))
    }

    @Test
    fun `FR-LAY-07 group keys that are app objects are taken by identity without calling their hashCode`() {
        val key = object {
            override fun hashCode(): Int = throw AssertionError("app code must not run on the main thread")
        }

        assertEquals(System.identityHashCode(key), CompositionReader.keyOf(key))
        assertEquals(42, CompositionReader.keyOf(42))
        assertEquals(0, CompositionReader.keyOf(null))
    }
}
