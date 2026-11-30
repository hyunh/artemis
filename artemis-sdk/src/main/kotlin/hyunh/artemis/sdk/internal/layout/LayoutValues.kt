package hyunh.artemis.sdk.internal.layout

import hyunh.artemis.core.Rect
import hyunh.artemis.core.Visibility
import kotlin.math.roundToInt

/*
 * 레이아웃 캡처가 Android 값을 Host로 보낼 값으로 바꾸는 규칙. Android 타입을 쓰지 않아 기기 없이 테스트한다.
 */

/** 문자열 속성 하나의 최대 길이. 긴 텍스트가 캡처 메시지를 키우지 않게 한다. */
internal const val MAX_TEXT_LENGTH = 500

/** 캡처 하나에 담는 노드 수(View와 Compose 합계)의 상한. 메인 스레드 점유와 메시지 크기를 묶어 둔다. */
internal const val MAX_NODES = 5_000

/** `0xAARRGGBB` 색을 `#AARRGGBB`로. */
internal fun colorString(argb: Int): String = "#%08X".format(argb)

/** `View.getVisibility()` 값. 모르는 값은 보이는 것으로 본다. */
internal fun visibilityOf(value: Int): Visibility = when (value) {
    VIEW_INVISIBLE -> Visibility.Invisible
    VIEW_GONE -> Visibility.Gone
    else -> Visibility.Visible
}

private const val VIEW_INVISIBLE = 4
private const val VIEW_GONE = 8

/** 클래스 이름에서 패키지를 뺀 것. 중첩 클래스는 `Outer$Inner` 그대로 둔다. */
internal fun simpleName(className: String): String = className.substringAfterLast('.')

/** 어떤 기준점에 대한 실수 좌표를, 기준점의 화면 위치([offsetX], [offsetY])를 더해 화면 기준 정수 좌표로. */
internal fun screenRect(left: Float, top: Float, right: Float, bottom: Float, offsetX: Int, offsetY: Int): Rect =
    Rect(left.roundToInt() + offsetX, top.roundToInt() + offsetY, right.roundToInt() + offsetX, bottom.roundToInt() + offsetY)

/** 길면 잘라 끝에 `…`를 붙인다. */
internal fun String.clipped(max: Int = MAX_TEXT_LENGTH): String = if (length <= max) this else take(max) + "…"

/**
 * semantics 속성 값을 사람이 읽을 문자열로. 값이 없는 표시용 속성(`Heading`, `Disabled` 등은 값이 `Unit`)은
 * `true`로 나타낸다. 목록은 쉼표로 잇는다.
 */
internal fun describeValue(value: Any?): String = when (value) {
    null -> "null"
    Unit -> "true"
    is Collection<*> -> value.joinToString(", ") { describeValue(it) }
    else -> value.toString()
}.clipped()

/**
 * 창 제목.
 *
 * @param activityName 창이 속한 액티비티의 클래스 단순 이름
 * @param isActivityWindow 그 액티비티 자신의 창인지(다이얼로그·팝업이 아닌지)
 * @param layoutTitle 창의 `WindowManager.LayoutParams.title`
 */
internal fun windowTitle(activityName: String?, isActivityWindow: Boolean, layoutTitle: String?, packageName: String, type: Int): String {
    if (isActivityWindow && activityName != null) return activityName
    val title = layoutTitle?.takeIf { it.isNotBlank() && it != packageName }
    return when {
        title != null -> title.substringAfterLast('/').clipped(100)
        type == WINDOW_TYPE_APPLICATION -> if (activityName != null) "Dialog ($activityName)" else "Dialog"
        else -> "Window"
    }
}

/** `WindowManager.LayoutParams.TYPE_APPLICATION`. 다이얼로그가 쓴다. */
internal const val WINDOW_TYPE_APPLICATION = 2

/**
 * 창을 아래에서 위 순서로. 창 종류(`LayoutParams.type`)가 낮을수록 아래이고, 같으면 먼저 추가된 창이 아래다.
 * 프레임워크의 실제 z 순서를 읽을 수 없어 근사한다. 액티비티 < 다이얼로그 < 팝업 < 시스템 창 순서는 맞는다.
 */
internal fun <T> bottomToTop(windows: List<T>, type: (T) -> Int): List<T> = windows.sortedBy(type)

/** 창 하나를 찍는 방법. */
internal enum class ScreenshotMethod {
    /** API 34+. 창마다 PixelCopy로 찍는다. 메인 스레드를 쓰지 않는다. */
    PixelCopyView,

    /** API 26~33. 액티비티의 Window로 PixelCopy. 액티비티 자신의 창만 된다. */
    PixelCopyWindow,

    /** API 24~25. 메인 스레드에서 절반 해상도로 software draw. */
    SoftwareHalf,

    /** 이 창은 찍지 못한다. */
    None,
}

internal fun screenshotMethod(sdkInt: Int, isActivityWindow: Boolean): ScreenshotMethod = when {
    sdkInt >= 34 -> ScreenshotMethod.PixelCopyView
    sdkInt >= 26 -> if (isActivityWindow) ScreenshotMethod.PixelCopyWindow else ScreenshotMethod.None
    else -> ScreenshotMethod.SoftwareHalf
}

/** software draw의 배율. 메인 스레드 점유를 줄이려 절반으로 그린다. */
internal const val SOFTWARE_SCALE = 0.5f

/**
 * 캡처의 참고 사항 중 스크린샷에서 나오는 것.
 *
 * @param unsupported 이 API 레벨에서 찍을 수 없는 창의 제목
 * @param failed 찍으려 했지만 실패한 창의 제목
 */
internal fun screenshotNotes(sdkInt: Int, unsupported: List<String>, failed: List<String>): List<String> = buildList {
    if (sdkInt < 26) {
        add("API $sdkInt: 스크린샷을 절반 해상도 software draw로 찍었다. SurfaceView·TextureView 내용은 빠질 수 있다")
    }
    if (unsupported.isNotEmpty()) {
        add("스크린샷이 없는 창: ${unsupported.joinToString(", ")} (API $sdkInt 에서는 액티비티 창만 찍을 수 있다)")
    }
    if (failed.isNotEmpty()) {
        add("스크린샷을 찍지 못한 창: ${failed.joinToString(", ")}")
    }
}

/**
 * 창 표면을 찍은 이미지에서 창 영역만 남길 때 왼쪽·위에서 잘라 낼 크기. 그림자가 있는 창(다이얼로그 등)은 표면이
 * 창보다 사방으로 같은 만큼 크다. 크기가 같거나 작으면 자르지 않는다(`null`).
 */
internal fun surfaceInset(imageWidth: Int, imageHeight: Int, windowWidth: Int, windowHeight: Int): Pair<Int, Int>? {
    if (imageWidth < windowWidth || imageHeight < windowHeight) return null
    if (imageWidth == windowWidth && imageHeight == windowHeight) return null
    return (imageWidth - windowWidth) / 2 to (imageHeight - windowHeight) / 2
}

/** 노드 수 상한을 세는 계수기. 메인 스레드 순회가 노드마다 한 번 [take]한다. */
internal class NodeBudget(private val max: Int = MAX_NODES) {
    var used = 0
        private set

    /** 상한에 닿아 노드를 빼야 했는지. */
    var exhausted = false
        private set

    /** 노드 하나를 더 담아도 되면 `true`. */
    fun take(): Boolean {
        if (used >= max) {
            exhausted = true
            return false
        }
        used++
        return true
    }

    fun note(): String? = if (exhausted) "노드가 많아 ${max}개에서 잘랐다. 나머지 노드는 빠졌다" else null
}
