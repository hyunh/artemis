package hyunh.artemis.host.ui

import hyunh.artemis.core.Insets
import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.Rect
import hyunh.artemis.core.Visibility
import hyunh.artemis.host.layout.AutoRefreshNotice
import hyunh.artemis.host.layout.CaptureFailure
import hyunh.artemis.host.layout.LayoutSnapshot
import java.time.ZoneId
import kotlin.math.roundToInt
import kotlin.time.Duration

/** One section of the property panel. */
data class PropertySection(val title: String, val rows: List<Pair<String, String>>)

/**
 * The property panel content of a node. Lengths are written in px, with dp alongside when [density] is usable.
 *
 * @param window the title of the window containing the node
 */
fun propertySections(node: LayoutNode, window: String, density: Float): List<PropertySection> = buildList {
    val dp = Dp(density)
    add(
        PropertySection(
            "노드",
            listOf(
                "종류" to if (node.kind == NodeKind.View) "View" else "Compose",
                "이름" to node.name,
                "창" to window,
            ),
        ),
    )
    add(
        PropertySection(
            "위치와 크기",
            listOf(
                "x, y" to dp.pair(node.bounds.left, node.bounds.top),
                "너비 × 높이" to dp.size(node.bounds),
                "좌, 상, 우, 하" to dp.list(node.bounds.left, node.bounds.top, node.bounds.right, node.bounds.bottom),
            ),
        ),
    )
    node.view?.let { view ->
        add(
            PropertySection(
                "View",
                listOf(
                    "클래스" to view.className,
                    "id" to (view.resourceId ?: "없음"),
                    "padding (좌, 상, 우, 하)" to dp.insets(view.padding),
                    "margin (좌, 상, 우, 하)" to (view.margin?.let(dp::insets) ?: "해당 없음"),
                    "visibility" to view.visibility.label,
                    "alpha" to view.alpha.toString(),
                    "background" to (view.background ?: "없음"),
                ),
            ),
        )
    }
    node.semantics?.let { semantics ->
        add(
            PropertySection(
                "Semantics",
                buildList {
                    if (semantics.text.isEmpty()) add("text" to "없음")
                    semantics.text.forEach { add("text" to it) }
                    add("contentDescription" to (semantics.contentDescription ?: "없음"))
                    add("testTag" to (semantics.testTag ?: "없음"))
                    add("role" to (semantics.role ?: "없음"))
                    addAll(semantics.properties)
                },
            ),
        )
    }
}

/** The name shown in a tree row. Views append the resource id; Compose nodes append the testTag or text. */
fun nodeLabel(node: LayoutNode): String {
    val detail = node.view?.resourceId?.let { "#$it" }
        ?: node.semantics?.testTag?.let { "[$it]" }
        ?: node.semantics?.text?.firstOrNull()?.let { "\"${it.take(LABEL_TEXT_LIMIT)}\"" }
        ?: node.semantics?.contentDescription?.let { "(${it.take(LABEL_TEXT_LIMIT)})" }
    return if (detail == null) node.name else "${node.name} $detail"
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

/** Writes a px value like "48px (16dp)". Only px if the density is zero or less, or not a number. */
private class Dp(density: Float) {
    private val density = density.takeIf { it.isFinite() && it > 0f }

    fun pair(x: Int, y: Int) = list(x, y)

    fun size(rect: Rect): String {
        // Subtract as Long so absurd coordinates from the SDK cannot overflow.
        val values = listOf(rect.right.toLong() - rect.left, rect.bottom.toLong() - rect.top)
        return withDp("${values.joinToString(" × ")}px", values, " × ")
    }

    fun insets(insets: Insets) = list(insets.left, insets.top, insets.right, insets.bottom)

    fun list(vararg values: Int): String =
        withDp("${values.joinToString(", ")}px", values.map(Int::toLong), ", ")

    private fun withDp(px: String, values: List<Long>, separator: String): String {
        val density = density ?: return px
        return "$px (${values.joinToString(separator) { dpText(it / density) }}dp)"
    }
}

/** To one decimal place; whole numbers have no decimal point. */
internal fun dpText(value: Float): String {
    val tenths = (value * 10).roundToInt()
    return if (tenths % 10 == 0) "${tenths / 10}" else "${tenths / 10.0}"
}
