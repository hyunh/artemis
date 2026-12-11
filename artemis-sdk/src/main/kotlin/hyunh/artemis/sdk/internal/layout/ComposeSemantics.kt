package hyunh.artemis.sdk.internal.layout

import android.annotation.SuppressLint
import android.view.View
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.AccessibilityAction
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsPropertyKey
import hyunh.artemis.core.SemanticsAttributes

/** Whether the app contains Compose. Without it, [ComposeSemantics] is never touched. */
internal object ComposeSupport {
    val available: Boolean by lazy {
        runCatching { Class.forName("androidx.compose.ui.platform.ViewRootForTest", false, ComposeSupport::class.java.classLoader) }
            .isSuccess
    }
}

/**
 * Copies the Compose semantics tree.
 *
 * Compose types are referenced only in this object. Compose is present only at compile time and the app's own copy is
 * used at runtime, so call this only when [ComposeSupport.available] is true.
 *
 * The tree is built from unmerged semantics. Every node remains and the bounds are fine-grained, which makes it easy to
 * find the node at a point on screen. Nodes that merge their descendants get the merged values as separate `Merged …`
 * properties.
 *
 * On the main thread, only the bounds and a copy of the configuration (`SemanticsConfiguration.copy`) are taken for
 * each node. Walking the configuration into strings and building the merged values happen on the copies, on the
 * capture thread that calls [RawSemantics.attributes]. Both cost in proportion to the node count, and on the main
 * thread they exceeded one frame (16ms) even on a typical screen (about 90 nodes).
 */
// ViewRootForTest is an API opened for testing. Reading the app's semantics in debug builds matches this SDK's
// purpose, so it is used.
@SuppressLint("VisibleForTests")
internal object ComposeSemantics {
    fun isComposeRoot(view: View): Boolean = view is ViewRootForTest

    /**
     * Semantics roots of [view]. Called on the main thread. [viewNumber] is [view]'s number in [ViewKeys], which keys
     * the nodes together with their semantics ids. Each node uses one unit of [budget]; once it runs out, what
     * lies below is left out. [checkpoint] is called before reading each node so work can pause there and resume.
     * Coordinates are relative to the Compose root (= [view]).
     *
     * While paused, the screen may change (a list scrolls, etc.) and child nodes fetched earlier may have been detached.
     * Such nodes cannot be read, so only that node and its descendants are left out and reported through [onDetached].
     * The rest of the tree is sent as is.
     */
    suspend fun snapshot(view: View, viewNumber: Int, budget: NodeBudget, checkpoint: Checkpoint, onDetached: () -> Unit): List<RawSemantics> {
        val owner = (view as ViewRootForTest).semanticsOwner
        return listOfNotNull(copy(owner.unmergedRootSemanticsNode, budget, checkpoint, onDetached)?.toRaw(viewNumber))
    }

    /** One node taken on the main thread. The configuration is a copy. */
    private class Copied(
        val config: SemanticsConfiguration,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val children: List<Copied>,
        /** `SemanticsNode.id`. Stays the same while the node stays in the composition. */
        val semanticsId: Int,
    ) {
        fun toRaw(viewNumber: Int): RawSemantics = RawSemantics(
            left, top, right, bottom, { attributesOf(this) }, children.map { it.toRaw(viewNumber) },
            key = semanticsNodeKey(viewNumber, semanticsId),
        )
    }

    private suspend fun copy(node: SemanticsNode, budget: NodeBudget, checkpoint: Checkpoint, onDetached: () -> Unit): Copied? {
        checkpoint.checkpoint()
        // Window-relative bounds (boundsInWindow) recompute the window transform for every node and are slower.
        // Translating to screen coordinates happens during assembly. boundsInRoot applies ancestor clipping, so a node
        // scrolled out of view comes back with size 0. To send the real position and size like for Views, position and
        // size are read separately. The Host decides visibility by comparing with ancestor bounds.
        val read = try {
            if (node.layoutInfo.isAttached) {
                val position = node.positionInRoot
                val size = node.size
                Read(node.config.copy(), position.x, position.y, position.x + size.width, position.y + size.height, node.children)
            } else {
                null
            }
        } catch (_: IllegalStateException) {
            // Compose throws this when reading the coordinates of a detached node: it detached between the check and the read.
            null
        }
        if (read == null) {
            onDetached()
            return null
        }
        if (!budget.take()) return null
        return Copied(
            config = read.config,
            left = read.left,
            top = read.top,
            right = read.right,
            bottom = read.bottom,
            children = read.children.mapNotNull { copy(it, budget, checkpoint, onDetached) },
            semanticsId = node.id,
        )
    }

    /** Values read from one node. The children are nodes not read yet. */
    private class Read(
        val config: SemanticsConfiguration,
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val children: List<SemanticsNode>,
    )

    /**
     * The merged configuration Compose builds when [node] merges its descendants, using the same rules as Compose: it
     * stops at children that merge their own descendants, does not merge below nodes that clear semantics
     * (`clearAndSetSemantics`), and combines values with each property's merge rule (`SemanticsPropertyKey.merge`).
     * Descendants left out by the node limit are not reflected.
     */
    private fun mergedConfigOf(node: Copied): SemanticsConfiguration {
        val merged = node.config.copy()
        mergeDescendants(node, merged)
        return merged
    }

    private fun mergeDescendants(node: Copied, into: SemanticsConfiguration) {
        if (node.config.isClearingSemantics) return
        for (child in node.children) {
            if (child.config.isMergingSemanticsOfDescendants) continue
            for ((key, value) in child.config) {
                @Suppress("UNCHECKED_CAST")
                val mergeKey = key as SemanticsPropertyKey<Any?>
                mergeKey.merge(into.getOrElseNullable(mergeKey) { null }, value)?.let { into[mergeKey] = it }
            }
            mergeDescendants(child, into)
        }
    }

    /** Called off the main thread. Never throws. */
    private fun attributesOf(node: Copied): SemanticsAttributes = try {
        val config = node.config
        var text = emptyList<String>()
        var contentDescription: String? = null
        var testTag: String? = null
        var role: String? = null
        val properties = mutableListOf<Pair<String, String>>()
        for ((key, value) in config) {
            when (key) {
                SemanticsProperties.Text -> text = (value as? List<*>).orEmpty().map { it.toString().clipped() }
                SemanticsProperties.ContentDescription -> contentDescription = describe(value)
                SemanticsProperties.TestTag -> testTag = describe(value)
                SemanticsProperties.Role -> role = describe(value)
                else -> properties += key.name to describe(value)
            }
        }
        if (config.isMergingSemanticsOfDescendants) {
            properties += "MergeDescendants" to "true"
            for ((key, value) in mergedConfigOf(node)) {
                if (config.getOrElseNullable(key) { null } != value) properties += "Merged ${key.name}" to describe(value)
            }
        }
        SemanticsAttributes(text, contentDescription, testTag, role, properties)
    } catch (t: Throwable) {
        SemanticsAttributes(properties = listOf("Artemis" to "could not read semantics: ${t::class.java.simpleName}"))
    }

    /** Actions (click, etc.) show only their label instead of the lambda. If reading one value fails, only that value is left out. */
    private fun describe(value: Any?): String =
        runCatching { describeValue(readable(value)) }.getOrElse { "(${it::class.java.simpleName})" }

    private fun readable(value: Any?): Any? = when (value) {
        is AccessibilityAction<*> -> value.label ?: "(action)"
        is CustomAccessibilityAction -> value.label
        is List<*> -> value.map(::readable)
        is Function<*> -> "(function)"
        else -> value
    }
}
