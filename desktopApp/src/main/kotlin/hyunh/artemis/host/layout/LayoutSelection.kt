package hyunh.artemis.host.layout

import hyunh.artemis.core.LayoutNode

/**
 * What the user picked on the layout screen: the selected node and the collapsed tree rows. When a new capture arrives,
 * [moveTo] carries both over by [LayoutNode.key] (FR-LAY-11), so auto-refresh does not undo the user's choices.
 *
 * @property tree the capture [selected] and [collapsed] refer to
 * @property lost the selected node is not in the current capture any more
 */
data class LayoutSelection(
    val tree: LayoutTree? = null,
    val selected: NodeRef? = null,
    val collapsed: Set<NodeRef> = emptySet(),
    val lost: Boolean = false,
) {
    /**
     * The same choices on [next]. A node without a key (from an SDK that sends none) cannot be followed and is dropped
     * quietly, as before keys existed. A keyed node that is gone is reported through [lost].
     *
     * @param redirect where a key that is not in [next] went, when [next] shows the same screen another way (another
     *   [TreeMode], library Composables hidden). See [LayoutView.redirect]
     */
    fun moveTo(next: LayoutTree, redirect: (Long) -> Long? = { null }): LayoutSelection {
        val previous = tree
        if (previous === next) return this
        if (previous == null) return LayoutSelection(next)
        fun follow(ref: NodeRef): NodeRef? = previous.keyOf(ref).takeIf { it != LayoutNode.NO_KEY }?.let(next::refOf)
        // Only the selection is redirected: a collapsed row redirected to its parent would hide that parent's children.
        val followed = selected?.let { ref ->
            follow(ref) ?: previous.keyOf(ref).takeIf { it != LayoutNode.NO_KEY }?.let(redirect)?.let(next::refOf)
        }
        val gone = selected != null && followed == null && previous.keyOf(selected) != LayoutNode.NO_KEY
        return LayoutSelection(next, followed, collapsed.mapNotNull(::follow).toSet(), lost = gone || (lost && followed == null))
    }

    fun select(ref: NodeRef?): LayoutSelection = copy(selected = ref, lost = false)

    fun toggle(ref: NodeRef): LayoutSelection = copy(collapsed = if (ref in collapsed) collapsed - ref else collapsed + ref)

    /** Expands the ancestors of [ref] so its row is visible. */
    fun reveal(ref: NodeRef): LayoutSelection = copy(collapsed = collapsed - tree?.ancestors(ref).orEmpty().toSet())
}
