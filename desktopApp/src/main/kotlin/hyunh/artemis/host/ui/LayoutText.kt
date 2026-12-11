package hyunh.artemis.host.ui

import hyunh.artemis.core.ComposableAttributes
import hyunh.artemis.core.CompositionStatus
import hyunh.artemis.core.Insets
import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.Visibility
import hyunh.artemis.host.layout.AutoRefreshNotice
import hyunh.artemis.host.layout.CaptureFailure
import hyunh.artemis.host.layout.LayoutSnapshot
import hyunh.artemis.host.layout.LayoutState
import hyunh.artemis.host.layout.RestartFailure
import hyunh.artemis.host.layout.RestartState
import hyunh.artemis.host.layout.TreeMode
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlin.time.Duration

/**
 * One row of the property panel: an attribute name and its value. A row with [children] can be expanded to show them,
 * such as the four sides of padding.
 */
data class Property(val name: String, val value: String, val children: List<Property> = emptyList())

/**
 * The property panel content of a node, as attribute names and values in one flat list. Lengths are written in dp when
 * [density] is usable, otherwise in px. A Composable also shows the semantics of the node [linked] to it, which is what
 * it draws.
 *
 * @param window the title of the window containing the node
 */
fun properties(node: LayoutNode, window: String, density: Float, linked: LayoutNode? = null): List<Property> = buildList {
    val length = Length(density)
    val bounds = node.bounds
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
    add(Property("x", length.of(bounds.left.toLong())))
    add(Property("y", length.of(bounds.top.toLong())))
    // Subtract as Long so absurd coordinates from the SDK cannot overflow.
    add(Property("width", length.of(bounds.right.toLong() - bounds.left)))
    add(Property("height", length.of(bounds.bottom.toLong() - bounds.top)))
    add(length.sides("bounds", bounds.left, bounds.top, bounds.right, bounds.bottom))
    node.view?.let { view ->
        add(Property("class", view.className))
        add(Property("id", view.resourceId ?: ABSENT))
        add(length.sides("padding", view.padding))
        // A View whose layout params have no margins has no margin row at all.
        view.margin?.let { add(length.sides("margin", it)) }
        add(Property("visibility", view.visibility.label))
        add(Property("alpha", view.alpha.toString()))
        add(Property("background", view.background ?: ABSENT))
    }
    (node.semantics ?: linked?.semantics)?.let { semantics ->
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
}

/** The value of an absent attribute. */
private const val ABSENT = "—"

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

/** Label of the Composition tree switch. */
const val COMPOSITION_LABEL = "Composition 트리"

/** Label of the button that restarts the app to record from its first screen. */
const val RESTART_LABEL = "앱 다시 시작"

/** Label of the check box that shows library-internal Composables. */
const val SHOW_LIBRARY_LABEL = "라이브러리 Composable 보이기"

/** Name of a tree mode. */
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
fun compositionNotice(state: LayoutState): CompositionNotice? {
    val composition = state.composition
    if (!composition.enabled) return null
    when (val restart = composition.restart) {
        RestartState.Restarting -> return CompositionNotice("앱을 다시 시작하는 중입니다. 다시 연결되면 첫 화면을 캡처합니다.")
        is RestartState.Failed -> return CompositionNotice("앱을 다시 시작하지 못했습니다. ${restart.failure.text}", offersRestart = true)
        RestartState.Idle -> Unit
    }
    composition.recording?.reason?.let { return CompositionNotice("Composition 트리를 켜지 못했습니다: $it") }
    return when (state.snapshot?.capture?.composition) {
        null, CompositionStatus.Recorded -> null
        CompositionStatus.NotRecorded -> CompositionNotice(
            "지금 화면은 Composition 트리를 켜기 전에 만들어져 기록이 없습니다. 화면을 다시 열거나, 앱을 다시 시작해 첫 화면부터 기록하세요.",
            offersRestart = true,
        )
        CompositionStatus.Partial -> CompositionNotice(
            "화면의 일부가 Composition 트리를 켜기 전에 만들어져 기록이 없습니다. 그 부분은 semantics 트리로 보입니다. " +
                "화면을 다시 열거나, 앱을 다시 시작해 첫 화면부터 기록하세요.",
            offersRestart = true,
        )
        CompositionStatus.Off -> CompositionNotice("Composition 트리를 켜기 전의 캡처입니다. 다시 캡처하세요.")
        CompositionStatus.NoCompose -> CompositionNotice("화면에 Compose로 그린 부분이 없습니다.")
        CompositionStatus.Unspecified -> CompositionNotice("앱의 SDK가 Composition 트리를 지원하지 않습니다. 앱의 Artemis SDK를 새 버전으로 올리세요.")
    }
}

private val RestartFailure.text: String
    get() = when (this) {
        RestartFailure.NotConnected -> "앱과 연결된 뒤 다시 누르세요."
        RestartFailure.NoReply -> "앱이 응답하지 않았습니다. $FROZEN_HINT"
        is RestartFailure.Refused -> "앱이 다시 시작할 때 기록을 켜 두지 못했습니다" + (reason?.let { ": $it" } ?: ".")
        RestartFailure.Disconnected -> "앱이 응답하기 전에 연결이 끊겼습니다."
        is RestartFailure.AdbFailed -> "adb가 앱을 다시 시작하지 못했습니다: $message"
        RestartFailure.NotReconnected -> "다시 시작한 앱이 연결되지 않았습니다. 앱이 화면에 떠 있는지 확인하세요."
    }

private const val LABEL_TEXT_LIMIT = 40

/** The message shown while waiting for a capture. */
const val CAPTURE_PENDING_TEXT = "캡처를 기다리는 중…"

/** The cause and next step when a capture failed. */
fun CaptureFailure.toMessage(timeout: Duration): ProblemMessage = when (this) {
    CaptureFailure.NotConnected -> ProblemMessage(
        "앱과 연결되어 있지 않아 캡처할 수 없습니다.",
        "SDK를 탑재한 앱을 기기에서 실행해 연결된 뒤 다시 캡처하세요.",
    )
    CaptureFailure.TimedOut -> ProblemMessage(
        "앱이 ${secondsText(timeout)}초 안에 캡처를 보내지 않았습니다.",
        "$FROZEN_HINT 앱의 SDK가 레이아웃 캡처를 지원하지 않는 버전일 수도 있습니다.",
    )
    CaptureFailure.Disconnected -> ProblemMessage(
        "캡처를 기다리는 중에 앱과의 연결이 끊겼습니다.",
        FROZEN_HINT,
    )
    is CaptureFailure.Rejected -> ProblemMessage(
        "앱이 캡처하지 못했습니다: $reason",
        "화면이 다 그려진 뒤 다시 캡처해 보세요.",
    )
    is CaptureFailure.Unreadable -> ProblemMessage(
        "받은 캡처를 해석하지 못했습니다: $detail",
        "다시 캡처해 보세요. 계속되면 앱의 SDK와 Host의 버전을 확인하세요.",
    )
}

/** Label of the auto-refresh switch. */
const val AUTO_REFRESH_LABEL = "자동 새로고침"

/** Shown while auto-refresh is on and working. */
const val AUTO_REFRESH_HINT = "앱 화면이 바뀌면 새로고침합니다. 스크린샷은 절반 해상도이며, '캡처'를 누르면 원본 해상도로 받습니다."

/** Shown when the selected node is not in the refreshed capture. */
const val SELECTION_LOST_TEXT = "선택한 요소가 새 화면에 없습니다. 트리나 스크린샷에서 다시 고르세요."

/** The cause and next step when auto-refresh stopped or was interrupted. */
fun AutoRefreshNotice.toMessage(): ProblemMessage = when (this) {
    AutoRefreshNotice.Unsupported -> ProblemMessage(
        "앱의 SDK가 자동 새로고침을 지원하지 않아 멈췄습니다.",
        "앱의 Artemis SDK를 새 버전으로 올리세요. '캡처'는 그대로 쓸 수 있습니다.",
    )
    AutoRefreshNotice.TimedOut -> ProblemMessage(
        "앱이 자동 새로고침 요청에 응답하지 않았습니다. 잠시 뒤 다시 시도합니다.",
        FROZEN_HINT,
    )
    is AutoRefreshNotice.Failed -> ProblemMessage(
        "자동 새로고침 중 캡처하지 못했습니다: $reason",
        "잠시 뒤 다시 시도합니다.",
    )
}

/** In seconds, to one decimal place; whole numbers have no decimal point. */
private fun secondsText(duration: Duration): String = dpText(duration.inWholeMilliseconds / 1000f)

private const val FROZEN_HINT =
    "앱이 백그라운드에 있으면 시스템이 프로세스를 정지시켰을 수 있습니다. 앱을 화면에 띄운 뒤 다시 캡처하세요."

/** One-line capture summary: time · window count · node count. */
fun LayoutSnapshot.summary(zone: ZoneId = ZoneId.systemDefault()): String =
    "${timeText(capture.capturedAtMs, zone)} 캡처 · 창 ${capture.windows.size}개 · 노드 ${tree.nodeCount}개"

private val Visibility.label: String
    get() = when (this) {
        Visibility.Visible -> "VISIBLE"
        Visibility.Invisible -> "INVISIBLE"
        Visibility.Gone -> "GONE"
    }

/** Writes lengths in dp like "16dp", or in px like "48px" if the density is zero or less, or not a number. */
private class Length(density: Float) {
    private val density = density.takeIf { it.isFinite() && it > 0f }

    fun of(px: Long): String {
        val density = density ?: return "${px}px"
        return "${dpText(px / density)}dp"
    }

    fun sides(name: String, insets: Insets) = sides(name, insets.left, insets.top, insets.right, insets.bottom)

    /** A row whose value lists the four sides and which expands to one row per side. */
    fun sides(name: String, left: Int, top: Int, right: Int, bottom: Int): Property {
        val children = listOf("left" to left, "top" to top, "right" to right, "bottom" to bottom)
            .map { (side, px) -> Property(side, of(px.toLong())) }
        return Property(name, children.joinToString(", ") { it.value }, children)
    }
}

/** To one decimal place; whole numbers have no decimal point. */
internal fun dpText(value: Float): String {
    val tenths = (value * 10).roundToInt()
    return if (tenths % 10 == 0) "${tenths / 10}" else "${tenths / 10.0}"
}
