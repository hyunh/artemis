package hyunh.artemis.sdk.internal.layout

import android.content.res.Resources
import android.graphics.drawable.ColorDrawable
import android.view.View
import android.view.ViewGroup
import java.util.WeakHashMap
import hyunh.artemis.core.Insets
import hyunh.artemis.core.Rect
import hyunh.artemis.core.ViewAttributes

/**
 * Copies the View tree into values. Called on the main thread and only reads values. Processing happens in
 * [TreeAssembler], off the main thread.
 *
 * @param notes where to add the capture's notes
 * @param checkpoint called before reading each node. Work can pause here and resume later so the main thread is not
 *   held for long
 * @param keys numbers that stay with each View across captures, for [hyunh.artemis.core.LayoutNode.key]
 * @param composeViews where to add the Views that draw Compose, in the order met
 */
internal class ViewSnapshotter(
    private val budget: NodeBudget,
    private val notes: MutableCollection<String>,
    private val checkpoint: Checkpoint,
    private val keys: ViewKeys = ViewKeys(),
    private val composeViews: MutableList<ComposeViewRef> = ArrayList(),
) {
    private val composeAvailable = ComposeSupport.available
    private val onScreen = IntArray(2)

    /** [view] and its descendants. `null` if the node limit was reached. */
    suspend fun snapshot(view: View): RawView? {
        checkpoint.checkpoint()
        if (!budget.take()) return null
        val number = keys.of(view)
        view.getLocationOnScreen(onScreen)
        val left = onScreen[0]
        val top = onScreen[1]
        val attributes = ViewAttributes(
            className = view.javaClass.name,
            resourceId = resourceName(view),
            padding = Insets(view.paddingLeft, view.paddingTop, view.paddingRight, view.paddingBottom),
            margin = (view.layoutParams as? ViewGroup.MarginLayoutParams)
                ?.let { Insets(it.leftMargin, it.topMargin, it.rightMargin, it.bottomMargin) },
            visibility = visibilityOf(view.visibility),
            alpha = view.alpha,
            background = when (val background = view.background) {
                null -> null
                is ColorDrawable -> colorString(background.color)
                else -> simpleName(background.javaClass.name)
            },
        )

        var role = roleOf(view)
        var semantics = emptyList<RawSemantics>()
        if (role == ViewRole.ComposeRoot) {
            composeViews += ComposeViewRef(view, number, left, top)
            try {
                var detached = 0
                semantics = ComposeSemantics.snapshot(view, number, budget, checkpoint) { detached++ }
                if (detached > 0) notes += "Left out ${detached} Compose nodes that left the screen during the capture"
            } catch (t: Throwable) {
                // For example, the API changed in a Compose version other than the minimum supported one. The View tree is still sent.
                role = ViewRole.Plain
                notes += "Could not read Compose semantics: ${t::class.java.simpleName} ${t.message.orEmpty()}".trim().clipped(200)
            }
        }

        val children = if (view is ViewGroup) {
            buildList {
                for (i in 0 until view.childCount) {
                    val child = view.getChildAt(i) ?: continue
                    snapshot(child)?.let(::add)
                }
            }
        } else {
            emptyList()
        }

        return RawView(
            bounds = Rect(left, top, left + view.width, top + view.height),
            attributes = attributes,
            role = role,
            children = children,
            semantics = semantics,
            key = viewNodeKey(number),
        )
    }

    private fun roleOf(view: View): ViewRole = when {
        !composeAvailable -> ViewRole.Plain
        ComposeSemantics.isComposeRoot(view) -> ViewRole.ComposeRoot
        view.javaClass.name == INTEROP_CONTAINER -> ViewRole.InteropContainer
        else -> ViewRole.Plain
    }

    /** `title`; framework ids are `android:content`. Ids created at runtime (`View.generateViewId`) have no name. */
    private fun resourceName(view: View): String? {
        val id = view.id
        if (id == View.NO_ID || id ushr 24 == 0) return null
        return try {
            val resources = view.resources ?: return null
            val entry = resources.getResourceEntryName(id)
            if (resources.getResourcePackageName(id) == "android") "android:$entry" else entry
        } catch (_: Resources.NotFoundException) {
            null
        }
    }

    private companion object {
        /** Container holding Views placed inside Compose. It is a Compose internal class, so it is recognized by name. */
        const val INTEROP_CONTAINER = "androidx.compose.ui.platform.AndroidViewsHandler"
    }
}

/**
 * A View that draws Compose, met while copying the View tree.
 *
 * @property number its number in [ViewKeys]
 * @property window index of its window in the capture, set once its window is done
 */
internal class ComposeViewRef(val view: View, val number: Int, val screenLeft: Int, val screenTop: Int) {
    var window: Int = -1
}

/**
 * Numbers that stay with each View object while it exists, so the same View gets the same
 * [hyunh.artemis.core.LayoutNode.key] in every capture. Views are held weakly, so a View the app drops is not kept
 * alive. Used on the main thread only.
 */
internal class ViewKeys {
    private val numbers = WeakHashMap<View, Int>()
    private var last = 0

    fun of(view: View): Int = numbers.getOrPut(view) { ++last }
}
