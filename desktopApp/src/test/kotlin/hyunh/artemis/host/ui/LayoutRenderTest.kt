package hyunh.artemis.host.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.use
import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.Rect
import hyunh.artemis.core.Screenshot
import hyunh.artemis.core.SemanticsAttributes
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.connection.ConnectionState
import hyunh.artemis.host.layout.CaptureFailure
import hyunh.artemis.host.layout.CaptureStatus
import hyunh.artemis.host.layout.LayoutSnapshot
import hyunh.artemis.host.layout.LayoutState
import hyunh.artemis.host.layout.SkiaScreenshotDecoder
import hyunh.artemis.host.layout.capture
import hyunh.artemis.host.layout.compose
import hyunh.artemis.host.layout.jpeg
import hyunh.artemis.host.layout.view
import hyunh.artemis.host.layout.window
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

/**
 * 레이아웃 화면을 화면 밖 장면에 실제로 그려, 그려야만 드러나는 오류(라이브러리 버전 불일치, 그리기 중 예외)가
 * 없는지 확인한다. 화면 내용을 픽셀로 대조하지는 않는다.
 */
class LayoutRenderTest {
    private val phone = Device("emulator-5554", DeviceState.Online, "Pixel")
    private val app = AppInfo("com.example.app", "1.0", 1, "0.1.0")

    /** 정상 창, 깨진 JPEG 창, 고아·순환 노드, 창 밖 좌표, 절반 해상도 스크린샷이 섞인 캡처. */
    private fun messyCapture() = capture(
        1,
        window(
            "MainActivity",
            Rect(0, 0, 1080, 2400),
            view(1, 0, Rect(0, 0, 1080, 2400), resourceId = "content"),
            view(2, 1, Rect(100, 100, 900, 900)),
            view(3, 99, Rect(-5000, -5000, -4000, -4000)), // 부모 없음, 창 밖
            view(4, 5, Rect(Int.MIN_VALUE, 0, Int.MAX_VALUE, 10)), // 4 ↔ 5 순환, 터무니없는 좌표
            view(5, 4, Rect(0, 0, 0, 0)),
            compose(6, 1, Rect(200, 1000, 800, 1100), SemanticsAttributes(text = listOf("확인"), testTag = "ok")),
            screenshot = Screenshot(jpeg(540, 1200), 540, 1200, 0.5f),
        ),
        window(
            "Dialog",
            Rect(100, 800, 980, 1600),
            view(1, 0, Rect(100, 800, 980, 1600)),
            screenshot = Screenshot(byteArrayOf(1, 2, 3), 880, 800, 1f),
        ),
        window("Toast", Rect(300, 2000, 780, 2100)),
        notes = listOf("API 33 이하라 다른 창은 찍지 못했습니다."),
    )

    @OptIn(ExperimentalComposeUiApi::class)
    private fun ImageComposeScene.click(x: Float, y: Float) {
        sendPointerEvent(PointerEventType.Press, Offset(x, y))
        sendPointerEvent(PointerEventType.Release, Offset(x, y))
        render()
    }

    @Test
    fun `FR-GUI-01 FR-LAY-03 FR-LAY-04 NFR-REL-05 손상된 캡처도 레이아웃 화면을 그리고 스크린샷을 눌러 고를 수 있다`() {
        val snapshot = LayoutSnapshot.of(messyCapture(), SkiaScreenshotDecoder())
        ImageComposeScene(width = 1400, height = 900).use { scene ->
            scene.setContent {
                MaterialTheme {
                    HostScreen(
                        state = ConnectionState.Connected(phone, app),
                        devices = listOf(phone),
                        target = phone,
                        entries = emptyList(),
                        layout = LayoutState(CaptureStatus.Idle, snapshot),
                        captureTimeout = 5.seconds,
                        onSelectDevice = {},
                        onClear = {},
                        onCapture = {},
                        initialFeature = Feature.Layout,
                    )
                }
            }
            scene.render()
            // 스크린샷 영역 여기저기를 누른다. 같은 곳을 두 번 눌러 다음 후보로도 넘어간다.
            for ((x, y) in listOf(700f to 400f, 700f to 400f, 690f to 600f, 1000f to 850f, 360f to 200f)) scene.click(x, y)
        }
    }

    @Test
    fun `FR-GUI-01 FR-LAY-01 캡처가 없을 때와 실패했을 때도 그린다`() {
        for (layout in listOf(
            LayoutState(),
            LayoutState(CaptureStatus.Pending(1)),
            LayoutState(CaptureStatus.Failed(CaptureFailure.TimedOut)),
        )) {
            ImageComposeScene(width = 1200, height = 700).use { scene ->
                scene.setContent {
                    MaterialTheme {
                        HostScreen(
                            state = ConnectionState.Waiting(null),
                            devices = emptyList(),
                            target = null,
                            entries = emptyList(),
                            layout = layout,
                            captureTimeout = 5.seconds,
                            onSelectDevice = {},
                            onClear = {},
                            onCapture = {},
                            initialFeature = Feature.Layout,
                        )
                    }
                }
                scene.render()
            }
        }
    }
}
