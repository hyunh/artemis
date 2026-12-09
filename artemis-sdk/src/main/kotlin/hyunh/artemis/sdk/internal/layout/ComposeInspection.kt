package hyunh.artemis.sdk.internal.layout

import android.annotation.SuppressLint
import android.view.View
import androidx.compose.runtime.tooling.CompositionData
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.LayoutInfo
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.isDebugInspectorInfoEnabled

/**
 * Access to the Composition that Compose records for inspection tools. Compose types are referenced only here and in
 * [CompositionReader], so call this only when [ComposeSupport.available] is true.
 *
 * Compose records a screen's composition only if `isDebugInspectorInfoEnabled` (a public global, the same one Android
 * Studio's Layout Inspector turns on) is on when the Compose View's content is set. Such a View carries, under the
 * `inspection_slot_table_set` tag, the set of compositions drawn in it and in what it hosts (lazy list items,
 * dialogs), and those compositions keep source information. A View created while it was off has no such tag.
 */
@SuppressLint("VisibleForTests")
internal object ComposeInspection {
    /** Whether recording is on. Main thread only. */
    var enabled: Boolean
        get() = isDebugInspectorInfoEnabled
        set(value) {
            isDebugInspectorInfoEnabled = value
        }

    /**
     * Id of the tag. It is a resource of the Compose UI library, merged into the app, so it is looked up at runtime.
     * `null` if it cannot be found (a Compose version that changed it).
     */
    private val slotTableSetId: Int? by lazy {
        runCatching { Class.forName("androidx.compose.ui.R\$id").getField("inspection_slot_table_set").getInt(null) }.getOrNull()
    }

    /** Whether [view] (a Compose View) was created while recording was on. Main thread. */
    fun isRecorded(view: View): Boolean = slotTableSetId?.let { view.getTag(it) is Set<*> } == true

    /** The compositions recorded under [view] (a Compose View). Main thread. */
    fun compositionsOf(view: View): List<CompositionData> {
        val id = slotTableSetId ?: return emptyList()
        return (view.getTag(id) as? Set<*>)?.filterIsInstance<CompositionData>().orEmpty()
    }

    /** The root layout of [view] (a Compose View): what the layouts of its top-level compositions are placed in. */
    fun rootOf(view: View): Any? = (view as ViewRootForTest).semanticsOwner.unmergedRootSemanticsNode.layoutInfo

    /** Reads layout nodes on the main thread. */
    val layouts: LayoutReader = object : LayoutReader {
        override fun read(node: Any): RawLayout? {
            val info = node as? LayoutInfo ?: return null
            if (!info.isAttached) return null
            val inner = info.coordinates
            if (!inner.isAttached) return null
            // The coordinates of a layout node are those of its content, inside its modifiers (padding, etc.). Its area
            // on screen starts at the outermost modifier, while its size (width, height) is already the outer one.
            val position = outermost(inner).positionInRoot()
            return RawLayout(
                ref = info,
                parent = info.parentInfo,
                left = position.x,
                top = position.y,
                right = position.x + info.width,
                bottom = position.y + info.height,
                placed = info.isPlaced,
                semanticsId = info.semanticsId,
            )
        }

        override fun rootOf(layout: RawLayout): Any? {
            var current = layout.ref as LayoutInfo
            while (true) current = current.parentInfo ?: return current
        }
    }

    /**
     * The outermost coordinates of the layout node whose content coordinates are [inner]: follow the modifiers outwards
     * until the next step would be the parent layout.
     */
    private fun outermost(inner: LayoutCoordinates): LayoutCoordinates {
        val parentLayout = inner.parentLayoutCoordinates
        var current = inner
        while (true) {
            val next = current.parentCoordinates ?: return current
            if (next === parentLayout) return current
            current = next
        }
    }
}
