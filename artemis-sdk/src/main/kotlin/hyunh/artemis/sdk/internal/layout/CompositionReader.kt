package hyunh.artemis.sdk.internal.layout

import androidx.compose.runtime.tooling.CompositionData
import androidx.compose.runtime.tooling.CompositionGroup

/** Reads the layout nodes met in a composition. Called on the main thread. */
internal interface LayoutReader {
    /** The layout [node] (a group's node) stands for, or `null` if it is not a layout node or is detached. */
    fun read(node: Any): RawLayout?

    /** The topmost layout [layout] is placed in: the root of the Compose View drawing it. */
    fun rootOf(layout: RawLayout): Any?
}

/** What became of one composition. */
internal sealed interface CompositionRead {
    class Done(val composition: RawComposition) : CompositionRead

    /** Holds no layout, or is drawn in a Compose View that is not on screen. Nothing to show. */
    data object Nothing : CompositionRead

    /**
     * Could not be read within the retries.
     *
     * @property changing it kept changing between slices, as opposed to failing for another reason
     */
    class Dropped(val changing: Boolean, val error: Throwable) : CompositionRead

    /** The capture's limit on groups ran out. */
    data object TooLarge : CompositionRead
}

/**
 * Walks a composition through the public tooling interfaces ([CompositionData], [CompositionGroup]) and copies, for
 * each group, its key, a reference to its source information and its layout values. Runs on the main thread, in the
 * slices of [SlicedWork]. Parsing and everything else happen off the main thread on the copies.
 *
 * Between slices the app may recompose. Compose then throws [ConcurrentModificationException] from the iterators
 * instead of handing out stale groups, so [checkpoint][Checkpoint.checkpoint] is only called right before taking the
 * next group: a change during a pause surfaces before anything stale is read. The composition is then read again from
 * the start, up to [maxRetries] times. Other compositions keep what was already read.
 *
 * `CompositionGroup.identity` is not used: it creates an anchor in the slot table, a write.
 */
internal class CompositionReader(
    private val layouts: LayoutReader,
    private val maxRetries: Int = MAX_RETRIES,
    /** Limit on the groups read in one capture, across compositions. Bounds main thread time on huge screens. */
    private var groupBudget: Int = MAX_GROUPS,
) {
    /** Groups read so far, retries included. */
    var groupsRead = 0
        private set

    /** Times a composition was read again. */
    var retries = 0
        private set

    /**
     * Reads [data]. [rootIndex] tells which Compose View on screen a root layout belongs to, or -1 if none; a
     * composition drawn elsewhere is abandoned as soon as its first layout shows it.
     */
    suspend fun read(data: CompositionData, checkpoint: Checkpoint, rootIndex: (Any?) -> Int): CompositionRead {
        var attempt = 0
        while (true) {
            try {
                return readOnce(data, checkpoint, rootIndex)
            } catch (e: TooLarge) {
                return CompositionRead.TooLarge
            } catch (e: RuntimeException) {
                // ConcurrentModificationException: the composition changed during a pause. Anything else may also come
                // from reading a composition that changed, so it is retried the same way, but reported as a failure.
                if (attempt++ >= maxRetries) return CompositionRead.Dropped(e is ConcurrentModificationException, e)
                retries++
                checkpoint.checkpoint()
            }
        }
    }

    private suspend fun readOnce(data: CompositionData, checkpoint: Checkpoint, rootIndex: (Any?) -> Int): CompositionRead {
        val builder = RawCompositionBuilder()
        var root = -1
        var placedIn: Any? = null
        var isMain = false
        val iterators = ArrayList<Iterator<CompositionGroup>>()
        val owners = ArrayList<Int>()
        iterators += data.compositionGroups.iterator()
        owners += -1
        while (iterators.isNotEmpty()) {
            val iterator = iterators.last()
            if (!iterator.hasNext()) {
                iterators.removeAt(iterators.size - 1)
                owners.removeAt(owners.size - 1)
                continue
            }
            checkpoint.checkpoint()
            val group = iterator.next()
            if (--groupBudget < 0) throw TooLarge()
            groupsRead++
            val index = builder.add(owners.last(), keyOf(group.key), group.sourceInfo)
            val layout = group.node?.let(layouts::read)
            if (layout != null) {
                if (builder.firstLayout == null) {
                    // The first layout in a top-down walk has no layout above it in this composition, so it tells where
                    // the composition is drawn.
                    val top = layouts.rootOf(layout)
                    root = rootIndex(top)
                    if (root < 0) return CompositionRead.Nothing
                    placedIn = layout.parent
                    isMain = layout.parent === top
                }
                builder.setLayout(index, layout)
            }
            iterators += group.compositionGroups.iterator()
            owners += index
        }
        if (builder.firstLayout == null) return CompositionRead.Nothing
        return CompositionRead.Done(builder.build(root, placedIn, isMain))
    }

    private class TooLarge : RuntimeException()

    companion object {
        /** Times one composition is read again after it changed between slices. */
        const val MAX_RETRIES = 3

        const val MAX_GROUPS = 200_000

        /**
         * A group key as an int. Keys are ints except for `key(…)` and similar groups, whose key is an object from the
         * app; only its identity is used, so no app code (`hashCode`) runs on the main thread.
         */
        fun keyOf(key: Any?): Int = when (key) {
            is Int -> key
            null -> 0
            is String -> key.hashCode()
            else -> System.identityHashCode(key)
        }
    }
}
