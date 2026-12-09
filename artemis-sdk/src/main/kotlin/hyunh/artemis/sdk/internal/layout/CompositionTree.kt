package hyunh.artemis.sdk.internal.layout

import hyunh.artemis.core.ComposableAttributes
import hyunh.artemis.core.CompositionStatus
import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.NodeKind
import java.util.IdentityHashMap
import kotlin.math.max
import kotlin.math.min

/*
 * Values copied from the Composition on the main thread, and turning them into the Composable nodes sent to the Host.
 * Uses no Android or Compose types, so it runs off the main thread and is tested without a device.
 */

/**
 * One layout node (a Compose `LayoutInfo`) met while reading a composition. Coordinates are relative to the View that
 * draws Compose.
 *
 * @property ref the layout node itself. Only compared by identity off the main thread, never read
 * @property parent the layout node it is placed in ([ref] of another layout, or the root of the Compose View)
 * @property placed whether it is placed. A layout that is not placed (a prefetched list item, etc.) has no position
 * @property semanticsId its id, equal to the id of its semantics node when it has one
 */
internal class RawLayout(
    val ref: Any,
    val parent: Any?,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val placed: Boolean,
    val semanticsId: Int,
)

/**
 * The groups of one composition, in a top-down walk (parents before children).
 *
 * @property root index of the Compose View it is drawn in ([ComposeRoot])
 * @property placedIn [RawLayout.parent] of its first top-level layout: the root of the Compose View for the composition
 *   of `setContent`, or a layout of another composition for a subcomposition (a lazy list item, etc.)
 * @property isMain whether its layouts are placed directly in the root of the Compose View
 */
internal class RawComposition(
    val root: Int,
    val placedIn: Any?,
    val isMain: Boolean,
    val parents: IntArray,
    val keys: IntArray,
    val sourceInfo: Array<String?>,
    /** Index into [layouts] of each group's layout node, or -1. */
    val layoutOf: IntArray,
    val layouts: List<RawLayout>,
) {
    val size: Int get() = parents.size
}

/** Collects the groups of one composition during the walk on the main thread. */
internal class RawCompositionBuilder {
    private var parents = IntArray(64)
    private var keys = IntArray(64)
    private var sourceInfo = arrayOfNulls<String>(64)
    private var layoutOf = IntArray(64)
    private val layouts = ArrayList<RawLayout>()
    var size = 0
        private set

    /** Adds a group under [parent] (-1 at the top) and returns its index. */
    fun add(parent: Int, key: Int, info: String?): Int {
        if (size == parents.size) {
            val capacity = size * 2
            parents = parents.copyOf(capacity)
            keys = keys.copyOf(capacity)
            sourceInfo = sourceInfo.copyOf(capacity)
            layoutOf = layoutOf.copyOf(capacity)
        }
        parents[size] = parent
        keys[size] = key
        sourceInfo[size] = info
        layoutOf[size] = -1
        return size++
    }

    fun setLayout(group: Int, layout: RawLayout) {
        layoutOf[group] = layouts.size
        layouts += layout
    }

    val firstLayout: RawLayout? get() = layouts.firstOrNull()

    fun build(root: Int, placedIn: Any?, isMain: Boolean) = RawComposition(
        root, placedIn, isMain, parents.copyOf(size), keys.copyOf(size), sourceInfo.copyOf(size), layoutOf.copyOf(size), layouts.toList(),
    )
}

/**
 * A View that draws Compose, as known to the assembly.
 *
 * @property number its number in [ViewKeys]
 * @property screenLeft its position on screen, added to the coordinates of its layouts
 */
internal class ComposeRoot(val number: Int, val screenLeft: Int, val screenTop: Int)

/** Limit on the number of Composable nodes in one capture, counted apart from [MAX_NODES]. */
internal const val MAX_COMPOSABLES = 10_000

/** Parsed source information, kept for the session: the strings are compiler constants, so they repeat. */
internal class SourceInfoCache {
    private val parsed = HashMap<String, SourceInfo>()

    fun of(text: String): SourceInfo = parsed.getOrPut(text) { SourceInfo.parse(text) }
}

/**
 * Turns the compositions of one window into Composable nodes.
 *
 * - A node is a named call (a Composable function, not a lambda) whose groups hold at least one placed layout.
 *   Everything else (`remember`, effects, lambdas, control flow groups) is left out and its nodes go to the nearest
 *   node above
 * - Its area is that of its own layout, or the union of the topmost layouts below it
 * - It links to the semantics node of its layout, or of the only topmost layout below it
 * - It is library-internal if it is called from code in a Compose library package or from an unknown place
 * - The roots of the composition of `setContent` go under the View node that draws Compose. A subcomposition (lazy
 *   list item, `SubcomposeLayout` slot) goes under the node of the layout it is placed in
 * - Its key stays the same while the same call stays in the composition: a hash of the group keys on the path from the
 *   composition root, with the position among siblings of the same key. Bit 63 is set, so it never collides with View
 *   or semantics keys ([viewNodeKey], [semanticsNodeKey]) and is never 0
 *
 * @param nextId hands out node ids, continuing those of the window's other nodes
 */
internal class ComposableAssembler(
    private val cache: SourceInfoCache,
    private val budget: NodeBudget = NodeBudget(MAX_COMPOSABLES),
    private val nextId: () -> Int,
) {
    /**
     * @param nodes the window's View and semantics nodes, to find the View drawing Compose and the semantics nodes
     * @param roots the Compose Views of the capture, indexed by [RawComposition.root]
     * @param compositions the compositions drawn in this window
     */
    fun assemble(nodes: List<LayoutNode>, roots: List<ComposeRoot>, compositions: List<RawComposition>): List<LayoutNode> {
        // The sets compositions come from have no order. Subcompositions placed in the same layout (lazy list items)
        // become siblings, so they are ordered as they appear on screen.
        val compositions = compositions.sortedWith(
            compareBy<RawComposition>({ !it.isMain }, { it.layouts.firstOrNull()?.top ?: 0f }, { it.layouts.firstOrNull()?.left ?: 0f }),
        )
        val idOfKey = HashMap<Long, Int>(nodes.size * 2)
        for (node in nodes) if (node.key != LayoutNode.NO_KEY) idOfKey[node.key] = node.id
        // Where each layout is, so a subcomposition finds the composition and group it is placed in.
        val layoutAt = IdentityHashMap<Any, Pair<Int, Int>>()
        compositions.forEachIndexed { c, composition ->
            for (g in 0 until composition.size) {
                val layout = composition.layoutOf[g]
                if (layout >= 0) layoutAt[composition.layouts[layout].ref] = c to g
            }
        }
        val results = arrayOfNulls<Walked>(compositions.size)
        val out = ArrayList<LayoutNode>()

        // A subcomposition needs the composition it is placed in first: its parent node and key come from there.
        fun walk(c: Int, visiting: MutableSet<Int>) {
            if (results[c] != null || !visiting.add(c)) return
            val composition = compositions[c]
            val root = roots[composition.root]
            val host = if (composition.isMain) null else layoutAt[composition.placedIn]?.takeIf { it.first != c }
            if (host != null) walk(host.first, visiting)
            val hostWalk = host?.let { results[it.first] }
            val anchor = hostWalk?.nodeAbove(host.second) ?: idOfKey[viewNodeKey(root.number)] ?: LayoutNode.NO_PARENT
            val base = when {
                composition.isMain -> mix(SEED, root.number)
                hostWalk != null -> mix(hostWalk.chain[host.second], composition.layouts.firstOrNull()?.semanticsId ?: 0)
                else -> mix(mix(SEED, root.number), composition.layouts.firstOrNull()?.semanticsId ?: 0)
            }
            results[c] = Walked(composition, root, anchor, base, idOfKey).also { it.emit(out) }
        }
        for (c in compositions.indices) walk(c, HashSet())
        return out
    }

    /** One composition worked through: its nodes, and for each group the node it belongs to. */
    private inner class Walked(
        private val composition: RawComposition,
        private val root: ComposeRoot,
        private val anchor: Int,
        base: Long,
        private val idOfKey: Map<Long, Int>,
    ) {
        private val size = composition.size
        private val parents = composition.parents

        /** Hash of the group keys from the composition root to each group. */
        val chain = LongArray(size)

        /** Node id of each group, or of the nearest group above it that is a node; [anchor] if none. */
        private val nodeOf = IntArray(size)

        private val info = arrayOfNulls<SourceInfo>(size)
        private val file = arrayOfNulls<String>(size)
        private val hash = arrayOfNulls<String>(size)
        private val cursors = arrayOfNulls<Cursor>(size)
        private val line = IntArray(size) { -1 }

        // Bounds of each group: its own layout, or the union of the topmost layouts below it.
        private val left = FloatArray(size) { Float.POSITIVE_INFINITY }
        private val top = FloatArray(size) { Float.POSITIVE_INFINITY }
        private val right = FloatArray(size) { Float.NEGATIVE_INFINITY }
        private val bottom = FloatArray(size) { Float.NEGATIVE_INFINITY }

        /** Number of topmost layouts in each group, and the layout when there is exactly one. */
        private val layoutCount = IntArray(size)
        private val onlyLayout = IntArray(size) { -1 }

        /** Whether the group sits under a layout that is not placed, which leaves its layouts without a position. */
        private val unplaced = BooleanArray(size)

        /**
         * The layout of each group, or -1. A virtual layout node (one per content of a `Layout` taking several contents,
         * such as `FlowRow`) is never placed and its children are placed in its parent, so it counts as no layout.
         */
        private val layoutOf = composition.layoutOf.copyOf()

        init {
            // A layout is virtual when the layouts below it are placed in something else.
            val layoutAbove = IntArray(size) { -1 }
            for (g in 0 until size) {
                val parent = parents[g]
                if (parent >= 0) layoutAbove[g] = if (composition.layoutOf[parent] >= 0) parent else layoutAbove[parent]
                val layout = composition.layoutOf[g]
                val above = layoutAbove[g]
                if (layout >= 0 && above >= 0) {
                    val outer = composition.layoutOf[above]
                    if (composition.layouts[layout].parent !== composition.layouts[outer].ref) layoutOf[above] = -1
                }
            }

            val ordinals = HashMap<Long, Int>()
            for (g in 0 until size) {
                val parent = parents[g]
                val text = composition.sourceInfo[g]
                val own = text?.let(cache::of)
                info[g] = own
                // Position of a call: the next one listed by the nearest group above that lists positions.
                if (own != null && own.isCall) line[g] = cursorAbove(parent)?.nextLine() ?: -1
                file[g] = own?.file ?: parent.takeIf { it >= 0 }?.let { file[it] }
                hash[g] = own?.packageHash?.takeIf { own.file != null } ?: parent.takeIf { it >= 0 }?.let { hash[it] }
                if (own != null && own.lines.isNotEmpty()) cursors[g] = Cursor(own)

                val parentChain = if (parent >= 0) chain[parent] else base
                val sibling = (parent.toLong() shl 32) or (composition.keys[g].toLong() and 0xFFFFFFFFL)
                val ordinal = ordinals.merge(sibling, 1, Int::plus)!! - 1
                chain[g] = mix(mix(parentChain, composition.keys[g]), ordinal)

                val layout = layoutOf[g]
                unplaced[g] = (parent >= 0 && unplaced[parent]) ||
                    (layout >= 0 && !composition.layouts[layout].placed)
            }
            // Bottom-up: children come after their parents, so walking backwards finishes each group before its parent.
            for (g in size - 1 downTo 0) {
                val layout = layoutOf[g]
                if (layout >= 0 && !unplaced[g]) {
                    val raw = composition.layouts[layout]
                    left[g] = raw.left
                    top[g] = raw.top
                    right[g] = raw.right
                    bottom[g] = raw.bottom
                    layoutCount[g] = 1
                    onlyLayout[g] = layout
                }
                val parent = parents[g]
                if (parent < 0 || layoutCount[g] == 0) continue
                // A group with its own layout covers its children; otherwise it gathers their topmost layouts.
                if (layoutOf[parent] >= 0 && !unplaced[parent]) continue
                left[parent] = min(left[parent], left[g])
                top[parent] = min(top[parent], top[g])
                right[parent] = max(right[parent], right[g])
                bottom[parent] = max(bottom[parent], bottom[g])
                layoutCount[parent] += layoutCount[g]
                onlyLayout[parent] = if (layoutCount[parent] == layoutCount[g]) onlyLayout[g] else -1
            }
        }

        private fun cursorAbove(group: Int): Cursor? {
            var g = group
            while (g >= 0) {
                cursors[g]?.let { return it }
                if (info[g] != null) return null
                g = parents[g]
            }
            return null
        }

        /** The node a child of [group] goes under. */
        fun nodeAbove(group: Int): Int = nodeOf[group]

        fun emit(out: MutableList<LayoutNode>) {
            for (g in 0 until size) {
                val parent = parents[g]
                val above = if (parent >= 0) nodeOf[parent] else anchor
                nodeOf[g] = above
                val own = info[g] ?: continue
                val name = own.name ?: continue
                if (!own.isCall || layoutCount[g] == 0 || !budget.take()) continue
                val id = nextId()
                nodeOf[g] = id
                val callerHash = if (parent >= 0) hash[parent] else null
                val linked = onlyLayout[g].takeIf { it >= 0 }?.let { composition.layouts[it].semanticsId }
                out += LayoutNode(
                    id = id,
                    parentId = above,
                    kind = NodeKind.Composable,
                    name = name.clipped(),
                    bounds = screenRect(left[g], top[g], right[g], bottom[g], root.screenLeft, root.screenTop),
                    key = chain[g] or Long.MIN_VALUE,
                    composable = ComposableAttributes(
                        file = (if (parent >= 0) file[parent] else null)?.clipped(),
                        line = if (line[g] >= 0) line[g] + 1 else 0,
                        library = callerHash == null || LibraryPackages.contains(callerHash),
                        semanticsNodeId = linked?.let { idOfKey[semanticsNodeKey(root.number, it)] } ?: LayoutNode.NO_PARENT,
                    ),
                )
            }
        }
    }

    private companion object {
        const val SEED = -0x340d631b7bdddcdbL

        /** Mixes [value] into [hash] (a 64-bit multiply-xorshift step), so keys spread over all 64 bits. */
        fun mix(hash: Long, value: Int): Long {
            var h = (hash xor value.toLong()) * -0x61c8864680b583ebL
            h = h xor (h ushr 29)
            return h * -0x4b47d5b1a5a5a5bdL
        }
    }
}

/** The status of a capture's Composition tree, from which Compose Views on screen were recorded. */
internal fun compositionStatus(recording: Boolean, composeViews: Int, recorded: Int): CompositionStatus = when {
    composeViews == 0 -> CompositionStatus.NoCompose
    !recording -> CompositionStatus.Off
    recorded >= composeViews -> CompositionStatus.Recorded
    recorded == 0 -> CompositionStatus.NotRecorded
    else -> CompositionStatus.Partial
}
