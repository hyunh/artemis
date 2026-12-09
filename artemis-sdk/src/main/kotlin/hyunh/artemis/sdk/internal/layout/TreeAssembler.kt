package hyunh.artemis.sdk.internal.layout

import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.Rect
import hyunh.artemis.core.SemanticsAttributes
import hyunh.artemis.core.ViewAttributes

/*
 * Values copied from the main thread (raw snapshots), and turning them into the flat node list sent to the Host.
 * Uses no Android types, so it runs off the main thread and is tested without a device.
 */

/**
 * Values copied from one View. Coordinates are already in screen space.
 *
 * @property key [LayoutNode.key] of this View
 */
internal class RawView(
    val bounds: Rect,
    val attributes: ViewAttributes,
    val role: ViewRole = ViewRole.Plain,
    val children: List<RawView> = emptyList(),
    /** Roots of the semantics tree when [role] is [ViewRole.ComposeRoot]. Coordinates are relative to this View. */
    val semantics: List<RawSemantics> = emptyList(),
    val key: Long = LayoutNode.NO_KEY,
)

/** Views handled specially when joining the tree. */
internal enum class ViewRole {
    Plain,

    /** View that draws Compose (AndroidComposeView). Its semantics tree is attached as children. */
    ComposeRoot,

    /** Intermediate container holding Views placed inside Compose (AndroidViewsHandler). Left out of the tree. */
    InteropContainer,
}

/**
 * Values copied from one Compose semantics node. Coordinates are floats relative to the View drawing Compose.
 *
 * @property attributes builds the attributes. It reads the copy taken on the main thread and turns it into strings, so
 *   it is called off the main thread
 * @property key [LayoutNode.key] of this node
 */
internal class RawSemantics(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val attributes: () -> SemanticsAttributes,
    val children: List<RawSemantics> = emptyList(),
    val key: Long = LayoutNode.NO_KEY,
)

/**
 * Turns raw snapshots into a [LayoutNode] list. Parents come before children.
 *
 * Ids are numbered from 1 so they do not collide across the whole capture (several windows). Use one instance per
 * capture.
 *
 * Joins View and Compose into one tree.
 * - Compose inside a View: semantics roots are attached under the View node that draws Compose
 * - A View inside Compose: the intermediate container is dropped, and the embedded View goes under the smallest
 *   semantics node enclosing it. Without such a node, it goes under the View drawing Compose. This decides by
 *   coordinates without reading Compose internals, so it is not tied to a Compose version
 */
internal class TreeAssembler {
    private var lastId = 0

    fun assemble(root: RawView): List<LayoutNode> = buildList { addView(root, LayoutNode.NO_PARENT) }

    /** A new id for a node added outside [assemble] (Composable nodes), unique in the same capture. */
    fun nextId(): Int = ++lastId

    private fun MutableList<LayoutNode>.addView(view: RawView, parentId: Int) {
        val id = ++lastId
        add(LayoutNode(id, parentId, NodeKind.View, simpleName(view.attributes.className), view.bounds, view = view.attributes, key = view.key))
        if (view.role != ViewRole.ComposeRoot) {
            for (child in view.children) addView(child, id)
            return
        }

        val semanticsNodes = mutableListOf<LayoutNode>()
        for (semantics in view.semantics) addSemantics(semantics, id, view, semanticsNodes)

        for (child in view.children) {
            if (child.role != ViewRole.InteropContainer) {
                addView(child, id)
                continue
            }
            for (embedded in child.children) {
                val parent = smallestContaining(semanticsNodes, embedded.bounds)?.id ?: id
                addView(embedded, parent)
            }
        }
    }

    private fun MutableList<LayoutNode>.addSemantics(
        semantics: RawSemantics,
        parentId: Int,
        root: RawView,
        collected: MutableList<LayoutNode>,
    ) {
        val bounds = screenRect(semantics.left, semantics.top, semantics.right, semantics.bottom, root.bounds.left, root.bounds.top)
        val attributes = semantics.attributes()
        val name = attributes.role ?: COMPOSE_NODE_NAME
        val node = LayoutNode(++lastId, parentId, NodeKind.Compose, name, bounds, semantics = attributes, key = semantics.key)
        add(node)
        collected += node
        for (child in semantics.children) addSemantics(child, node.id, root, collected)
    }

    /** The smallest node enclosing [bounds]. On equal area, the later (deeper) one. */
    private fun smallestContaining(nodes: List<LayoutNode>, bounds: Rect): LayoutNode? {
        var best: LayoutNode? = null
        for (node in nodes) {
            if (!node.bounds.encloses(bounds)) continue
            if (best == null || node.bounds.area <= best.bounds.area) best = node
        }
        return best
    }

    private fun Rect.encloses(other: Rect): Boolean =
        left <= other.left && top <= other.top && right >= other.right && bottom >= other.bottom

    private val Rect.area: Long get() = width.toLong() * height.toLong()

    companion object {
        /** Name of a Compose node without a role. */
        const val COMPOSE_NODE_NAME = "Node"
    }
}
