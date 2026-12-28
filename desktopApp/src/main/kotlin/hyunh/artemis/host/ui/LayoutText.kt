package hyunh.artemis.host.ui

import hyunh.artemis.core.ComposableAttributes
import hyunh.artemis.core.CompositionStatus
import hyunh.artemis.core.Insets
import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.Rect
import hyunh.artemis.core.SdkFeature
import hyunh.artemis.core.SemanticsAttributes
import hyunh.artemis.core.ViewAttributes
import hyunh.artemis.core.Visibility
import hyunh.artemis.host.layout.CaptureFailure
import hyunh.artemis.host.layout.LayoutSnapshot
import hyunh.artemis.host.layout.LayoutState
import hyunh.artemis.host.layout.RestartState
import hyunh.artemis.host.layout.TreeMode
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlin.time.Duration

/**
 * One row of the property panel: an attribute name and its value. A row with [children] can be expanded to show them,
 * such as the four sides of padding.
 *
 * @property unit the unit of a length value, shown beside the name so the value is a bare number
 */
data class Property(
    val name: String,
    val value: String,
    val children: List<Property> = emptyList(),
    val unit: String? = null,
) {
    /** The name as the panel shows it, with the unit if there is one, like "width (dp)". */
    val label: String get() = if (unit == null) name else "$name ($unit)"
}

/** The parts of the property panel, each under a heading of its own. */
enum class PropertyGroup { Element, Bounds, View, Semantics }

/**
 * The property panel content of a node, as attribute names and values. A group without attributes is left out. Lengths
 * are in dp when [density] is usable, otherwise in px, with the unit on the row rather than on the value. A Composable
 * also shows the semantics of the node [linked] to it, which is what it draws.
 *
 * @param window the title of the window containing the node
 */
fun properties(node: LayoutNode, window: String, density: Float, linked: LayoutNode? = null): Map<PropertyGroup, List<Property>> {
    val length = Length(density)
    return buildMap {
        put(PropertyGroup.Element, elementProperties(node, window))
        put(PropertyGroup.Bounds, boundsProperties(node.bounds, length))
        node.view?.let { put(PropertyGroup.View, viewProperties(it, length)) }
        (node.semantics ?: linked?.semantics)?.let { put(PropertyGroup.Semantics, semanticsProperties(it)) }
    }
}

private fun elementProperties(node: LayoutNode, window: String): List<Property> = buildList {
    add(Property("name", node.name))
    add(
        Property(
            "kind",
            when (node.kind) {
                NodeKind.View -> "View"
                NodeKind.Compose -> "Compose"
                NodeKind.Composable -> "Composable"
            },
        ),
    )
    add(Property("window", window))
    node.composable?.let { composable ->
        add(Property("callSite", callSite(composable)))
        add(Property("library", composable.library.toString()))
    }
}

private fun boundsProperties(bounds: Rect, length: Length): List<Property> = buildList {
    add(length.row("x", bounds.left.toLong()))
    add(length.row("y", bounds.top.toLong()))
    // Subtract as Long so absurd coordinates from the SDK cannot overflow.
    add(length.row("width", bounds.right.toLong() - bounds.left))
    add(length.row("height", bounds.bottom.toLong() - bounds.top))
    add(length.sides("bounds", bounds.left, bounds.top, bounds.right, bounds.bottom))
}

private fun viewProperties(view: ViewAttributes, length: Length): List<Property> = buildList {
    add(Property("class", view.className))
    add(Property("id", view.resourceId ?: ABSENT))
    add(length.sides("padding", view.padding))
    // A View whose layout params have no margins has no margin row at all.
    view.margin?.let { add(length.sides("margin", it)) }
    add(Property("visibility", view.visibility.label))
    add(Property("alpha", view.alpha.toString()))
    add(Property("background", view.background ?: ABSENT))
}

private fun semanticsProperties(semantics: SemanticsAttributes): List<Property> = buildList {
    add(
        when (semantics.text.size) {
            0 -> Property("text", ABSENT)
            1 -> Property("text", semantics.text.single())
            else -> Property(
                "text",
                semantics.text.joinToString(", "),
                semantics.text.mapIndexed { index, text -> Property("[$index]", text) },
            )
        },
    )
    add(Property("contentDescription", semantics.contentDescription ?: ABSENT))
    add(Property("testTag", semantics.testTag ?: ABSENT))
    add(Property("role", semantics.role ?: ABSENT))
    semantics.properties.forEach { (name, value) -> add(Property(name, value)) }
}

/** The ARGB value of a solid color written as `#AARRGGBB`, or `null` for anything else, such as a Drawable's name. */
fun solidColor(value: String): Int? =
    value.takeIf { it.length == 9 && it[0] == '#' }?.drop(1)?.toUIntOrNull(16)?.toInt()

/** What an attribute's value is, which decides its color. */
enum class ValueType { Absent, Number, Literal, Text }

/** One number, or several such as the sides of padding. */
private val NUMBERS = Regex("""-?\d+(\.\d+)?(, -?\d+(\.\d+)?)*""")

private val LITERALS = Visibility.entries.map { it.label } + listOf("true", "false", "null")

/** The type of a [value], told from how it is written: attributes of Compose arrive as text only. */
fun valueType(value: String): ValueType = when {
    value == ABSENT -> ValueType.Absent
    NUMBERS.matches(value) -> ValueType.Number
    value in LITERALS -> ValueType.Literal
    else -> ValueType.Text
}

/** The value of an absent attribute. */
const val ABSENT = "—"

/**
 * The name shown in a tree row. Views append the resource id; Compose nodes append the testTag or text, and so do
 * Composables, from the semantics node [linked] to them.
 */
fun nodeLabel(node: LayoutNode, linked: LayoutNode? = null): String {
    val semantics = node.semantics ?: linked?.semantics
    val detail = node.view?.resourceId?.let { "#$it" }
        ?: semantics?.testTag?.let { "[$it]" }
        ?: semantics?.text?.firstOrNull()?.let { "\"${it.take(LABEL_TEXT_LIMIT)}\"" }
        ?: semantics?.contentDescription?.let { "(${it.take(LABEL_TEXT_LIMIT)})" }
    return if (detail == null) node.name else "${node.name} $detail"
}

/** Where a Composable is called, as `File.kt:12`. */
fun callSite(composable: ComposableAttributes): String {
    val file = composable.file ?: return ABSENT
    return if (composable.line <= 0) file else "$file:${composable.line}"
}

/** Name of a tree mode. The same in every language: they are the names of the trees. */
val TreeMode.label: String
    get() = when (this) {
        TreeMode.Composables -> "Composable"
        TreeMode.Semantics -> "Semantics"
    }

/**
 * Something to tell about the Composition tree, below the capture bar.
 *
 * @property offersRestart whether to offer restarting the app, which records its screens from the start
 */
data class CompositionNotice(val text: String, val offersRestart: Boolean = false)

/** What to tell about the Composition tree in [state], or `null` if nothing. */
fun Strings.compositionNotice(state: LayoutState): CompositionNotice? {
    val composition = state.composition
    if (!composition.enabled) return null
    when (val restart = composition.restart) {
        RestartState.Restarting -> return CompositionNotice(restarting)
        is RestartState.Failed -> return CompositionNotice(restartFailed(restart.failure), offersRestart = true)
        RestartState.Idle -> Unit
    }
    composition.olderSdk?.let { sdk ->
        val message = needsNewerSdk(SdkFeature.CompositionTree, sdk)
        return CompositionNotice("${message.cause} ${message.action}")
    }
    composition.recording?.reason?.let { return CompositionNotice(recordingFailed(it)) }
    val status = state.snapshot?.capture?.composition ?: return null
    val text = composition(status) ?: return null
    return CompositionNotice(text, offersRestart = status == CompositionStatus.NotRecorded || status == CompositionStatus.Partial)
}

private const val LABEL_TEXT_LIMIT = 40

/** The cause and next step when a capture failed. */
fun Strings.captureFailure(failure: CaptureFailure, timeout: Duration): ProblemMessage =
    captureFailure(failure, secondsText(timeout))

/** In seconds, to one decimal place; whole numbers have no decimal point. */
private fun secondsText(duration: Duration): String = dpText(duration.inWholeMilliseconds / 1000f)

/** One-line capture summary: time · window count · node count. */
fun Strings.summary(snapshot: LayoutSnapshot, zone: ZoneId = ZoneId.systemDefault()): String =
    captureSummary(timeText(snapshot.capture.capturedAtMs, zone), snapshot.capture.windows.size, snapshot.tree.nodeCount)

/** The notes shown below the capture bar: the SDK's notes, then the windows drawn as an outline only. */
fun Strings.notes(snapshot: LayoutSnapshot): List<String> = snapshot.capture.notes + snapshot.outlinedWindows.map(::outlined)

private val Visibility.label: String
    get() = when (this) {
        Visibility.Visible -> "VISIBLE"
        Visibility.Invisible -> "INVISIBLE"
        Visibility.Gone -> "GONE"
    }

/** Writes lengths in dp, or in px if the density is zero or less, or not a number. The unit goes on the row. */
private class Length(density: Float) {
    private val density = density.takeIf { it.isFinite() && it > 0f }

    val unit: String = if (this.density == null) "px" else "dp"

    fun row(name: String, px: Long) = Property(name, of(px), unit = unit)

    private fun of(px: Long): String {
        val density = density ?: return "$px"
        return dpText(px / density)
    }

    fun sides(name: String, insets: Insets) = sides(name, insets.left, insets.top, insets.right, insets.bottom)

    /** A row whose value lists the four sides and which expands to one row per side. */
    fun sides(name: String, left: Int, top: Int, right: Int, bottom: Int): Property {
        val children = listOf("left" to left, "top" to top, "right" to right, "bottom" to bottom)
            .map { (side, px) -> row(side, px.toLong()) }
        return Property(name, children.joinToString(", ") { it.value }, children, unit)
    }
}

/** To one decimal place; whole numbers have no decimal point. */
internal fun dpText(value: Float): String {
    val tenths = (value * 10).roundToInt()
    return if (tenths % 10 == 0) "${tenths / 10}" else "${tenths / 10.0}"
}
