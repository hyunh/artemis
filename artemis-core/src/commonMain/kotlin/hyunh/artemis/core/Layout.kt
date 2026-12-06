package hyunh.artemis.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * 레이아웃 캡처의 시간 약속. SDK와 Host가 함께 쓴다.
 *
 * Host가 SDK보다 먼저 포기하면, SDK가 제한 시간 안에 정상으로 보낸 캡처를 Host가 버리게 된다. 그사이 다시 요청하면
 * SDK는 아직 캡처 중이라 거부한다. 그래서 Host의 대기 시간을 SDK의 상한보다 길게 둔다.
 */
object LayoutCaptureTimeouts {
    /** SDK가 캡처 하나에 쓰는 최대 시간. 넘으면 실패로 답한다. */
    val CAPTURE: Duration = 10.seconds

    /** Host가 요청을 보낸 뒤 응답을 기다리는 시간. SDK의 상한에 응답을 전송하는 여유를 더했다. */
    val RESPONSE: Duration = CAPTURE + 3.seconds
}

/** 화면 위의 사각형. 화면 기준 픽셀. */
data class Rect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top

    fun contains(x: Int, y: Int): Boolean = x in left until right && y in top until bottom
}

/** 상하좌우 여백. 픽셀. */
data class Insets(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    companion object {
        val ZERO = Insets(0, 0, 0, 0)
    }
}

/**
 * 창 하나의 캡처.
 *
 * @property title 예: 액티비티 클래스 이름, "Dialog"
 * @property screenshot 찍지 못했으면 `null`
 * @property nodes 부모가 자식보다 먼저 나온다
 */
data class WindowCapture(
    val title: String,
    val bounds: Rect,
    val screenshot: Screenshot?,
    val nodes: List<LayoutNode>,
)

/**
 * 창의 스크린샷.
 *
 * @property scale 화면 픽셀 대비 배율. 절반 해상도로 찍었으면 0.5
 */
class Screenshot(val jpeg: ByteArray, val width: Int, val height: Int, val scale: Float) {
    // ByteArray는 내용이 아니라 참조로 비교되므로 data class 대신 직접 구현한다.
    override fun equals(other: Any?): Boolean =
        other is Screenshot && jpeg.contentEquals(other.jpeg) && width == other.width && height == other.height && scale == other.scale

    override fun hashCode(): Int = ((jpeg.contentHashCode() * 31 + width) * 31 + height) * 31 + scale.hashCode()

    override fun toString(): String = "Screenshot(${width}x$height, ${jpeg.size}바이트, scale=$scale)"
}

/**
 * 트리의 노드 하나. 트리는 평평한 목록과 [parentId]로 나타낸다.
 *
 * @property id 캡처 안에서 하나. 0은 쓰지 않는다
 * @property parentId 0이면 창의 루트
 * @property name View는 클래스 단순 이름, Compose는 역할이나 "Node"
 * @property view [kind]가 [NodeKind.View]일 때의 속성
 * @property semantics [kind]가 [NodeKind.Compose]일 때의 속성
 */
data class LayoutNode(
    val id: Int,
    val parentId: Int,
    val kind: NodeKind,
    val name: String,
    val bounds: Rect,
    val view: ViewAttributes? = null,
    val semantics: SemanticsAttributes? = null,
) {
    companion object {
        const val NO_PARENT = 0
    }
}

enum class NodeKind { View, Compose }

/**
 * View의 속성.
 *
 * @property resourceId 리소스 id 이름. 없으면 `null`
 * @property margin `MarginLayoutParams`가 아니면 `null`
 * @property background 단색이면 "#AARRGGBB", 그 밖에는 Drawable 클래스 이름. 없으면 `null`
 */
data class ViewAttributes(
    val className: String,
    val resourceId: String?,
    val padding: Insets,
    val margin: Insets?,
    val visibility: Visibility,
    val alpha: Float,
    val background: String?,
)

enum class Visibility { Visible, Invisible, Gone }

/**
 * Compose 노드의 semantics.
 *
 * @property properties 위에 없는 semantics 속성 (이름 to 값)
 */
data class SemanticsAttributes(
    val text: List<String> = emptyList(),
    val contentDescription: String? = null,
    val testTag: String? = null,
    val role: String? = null,
    val properties: List<Pair<String, String>> = emptyList(),
)
