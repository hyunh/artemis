package hyunh.artemis.sdk.internal.layout

import hyunh.artemis.core.Rect
import hyunh.artemis.core.Visibility
import kotlin.math.max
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
 * 창의 `LayoutParams.title`은 사람이 읽기 어려운 때가 많아 다듬는다. 컴포넌트 이름(`패키지/클래스`)과 클래스 전체 이름은
 * 단순 이름으로 줄이고, `PopupWindow:1a2b`처럼 뒤에 붙은 해시는 뗀다. 다이얼로그 창은 흔히 띄운 액티비티의 이름을
 * 제목으로 물려받으므로, 그 이름이면 액티비티 창과 헷갈리지 않게 "Dialog (액티비티)"로 나타낸다.
 *
 * @param activityName 창이 속한 액티비티의 클래스 단순 이름
 * @param isActivityWindow 그 액티비티 자신의 창인지(다이얼로그·팝업이 아닌지)
 * @param layoutTitle 창의 `WindowManager.LayoutParams.title`
 */
internal fun windowTitle(activityName: String?, isActivityWindow: Boolean, layoutTitle: String?, packageName: String, type: Int): String {
    if (isActivityWindow && activityName != null) return activityName
    val title = layoutTitle?.trim()
        ?.takeIf { it.isNotEmpty() && it != packageName }
        ?.substringAfterLast('/')
        ?.let { if (QUALIFIED_CLASS_NAME.matches(it)) simpleName(it) else it.replace(HASH_SUFFIX, "") }
        ?.takeIf { it.isNotEmpty() && it != activityName }
    return when {
        title != null -> title.clipped(100)
        type == WINDOW_TYPE_APPLICATION -> if (activityName != null) "Dialog ($activityName)" else "Dialog"
        else -> "Window"
    }
}

/** `com.example.MainActivity` 같은 클래스 전체 이름. 점이 하나 이상 있고 공백이 없다. */
private val QUALIFIED_CLASS_NAME = Regex("""[A-Za-z_][\w$]*(\.[A-Za-z_][\w$]*)+""")

/** `PopupWindow:1a2b`의 `:1a2b`처럼 창 제목 뒤에 붙은 객체 해시. */
private val HASH_SUFFIX = Regex(""":[0-9a-fA-F]+$""")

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

/*
 * 스크린샷 합성. 창마다 따로 찍은 표면 이미지를 화면 크기의 한 장에 아래 창부터 그린 뒤, 창마다 자기 영역을 잘라 보낸다.
 * 위 창의 투명·반투명한 부분(다이얼로그 둘레, 바텀시트 뒤 scrim, 그림자)과 다이얼로그 뒤를 어둡게 하는 효과가
 * 아래 창과 섞인 채로 담기므로, Host가 창을 겹쳐 그리면 기기 화면과 같아진다. JPEG에는 투명도가 없어 창을 따로
 * 보내면 투명한 부분이 검게 칠해진다.
 *
 * 좌표는 모두 "화면 좌표 × 배율"이다(절반 해상도면 배율 0.5).
 */

/** 모든 창을 담는 합성 이미지의 크기. 화면 원점부터 가장 먼 창의 끝까지다. */
internal fun compositeSize(windows: List<Rect>, scale: Float): Pair<Int, Int> {
    val right = windows.maxOfOrNull { it.right } ?: 0
    val bottom = windows.maxOfOrNull { it.bottom } ?: 0
    return max(1, (right * scale).roundToInt()) to max(1, (bottom * scale).roundToInt())
}

/**
 * 창 표면 이미지를 합성 이미지 위 어디에 그릴지(왼쪽 위). 그림자 여백이 있는 표면은 창보다 사방으로 크므로 그만큼
 * 왼쪽 위로 옮겨, 그림자가 아래 창 위에 그려지게 한다.
 */
internal fun imageOrigin(window: Rect, imageWidth: Int, imageHeight: Int, scale: Float): Pair<Int, Int> {
    val left = (window.left * scale).roundToInt()
    val top = (window.top * scale).roundToInt()
    val inset = surfaceInset(imageWidth, imageHeight, (window.width * scale).roundToInt(), (window.height * scale).roundToInt())
    return if (inset == null) left to top else (left - inset.first) to (top - inset.second)
}

/** 합성 이미지에서 창 하나의 영역. 이미지 밖은 잘라 내고, 남는 것이 없으면 `null`. */
internal fun cropRect(window: Rect, scale: Float, imageWidth: Int, imageHeight: Int): Rect? {
    val left = (window.left * scale).roundToInt().coerceIn(0, imageWidth)
    val top = (window.top * scale).roundToInt().coerceIn(0, imageHeight)
    val right = (window.right * scale).roundToInt().coerceIn(0, imageWidth)
    val bottom = (window.bottom * scale).roundToInt().coerceIn(0, imageHeight)
    return Rect(left, top, right, bottom).takeIf { it.width > 0 && it.height > 0 }
}

/** 다이얼로그 뒤를 어둡게 하는 정도(0~1)를 합성할 때 덮을 검은색의 알파(0~255)로. */
internal fun dimAlpha(dimAmount: Float): Int =
    if (dimAmount.isNaN()) 0 else (dimAmount.coerceIn(0f, 1f) * 255).roundToInt()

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
