package hyunh.artemis.host.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.use
import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.ComposableAttributes
import hyunh.artemis.core.CompositionStatus
import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.Message
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.Rect
import hyunh.artemis.core.Screenshot
import hyunh.artemis.core.SemanticsAttributes
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.connection.ConnectionState
import hyunh.artemis.host.layout.CaptureFailure
import hyunh.artemis.host.layout.CaptureStatus
import hyunh.artemis.host.layout.CompositionState
import hyunh.artemis.host.layout.LayoutSnapshot
import hyunh.artemis.host.layout.LayoutState
import hyunh.artemis.host.layout.RestartFailure
import hyunh.artemis.host.layout.RestartState
import hyunh.artemis.host.layout.SkiaScreenshotDecoder
import hyunh.artemis.host.layout.capture
import hyunh.artemis.host.layout.compose
import hyunh.artemis.host.layout.jpeg
import hyunh.artemis.host.layout.view
import hyunh.artemis.host.layout.window
import kotlin.test.Test
import kotlin.time.Duration.Companion.seconds

/**
 * Actually draws the layout screen into an offscreen scene to check for errors that only show up when drawing (library
 * version mismatch, exceptions while drawing). Screen content is not compared pixel by pixel.
 */
class LayoutRenderTest {
    private val phone = Device("emulator-5554", DeviceState.Online, "Pixel")
    private val app = AppInfo("com.example.app", "1.0", 1, "0.1.0")

    /**
     * A capture mixing a normal window, a broken-JPEG window, orphan and cyclic nodes, off-window coordinates and a
     * half-resolution screenshot.
     */
    private fun messyCapture() = capture(
        1,
        window(
            "MainActivity",
            Rect(0, 0, 1080, 2400),
            view(1, 0, Rect(0, 0, 1080, 2400), resourceId = "content"),
            view(2, 1, Rect(100, 100, 900, 900)),
            view(3, 99, Rect(-5000, -5000, -4000, -4000)), // no parent, outside the window
            view(4, 5, Rect(Int.MIN_VALUE, 0, Int.MAX_VALUE, 10)), // 4 ↔ 5 cycle, absurd coordinates
            view(5, 4, Rect(0, 0, 0, 0)),
            compose(6, 1, Rect(200, 1000, 800, 1100), SemanticsAttributes(text = listOf("Confirm"), testTag = "ok")),
            screenshot = Screenshot(jpeg(540, 1200), 540, 1200, 0.5f),
        ),
        window(
            "Dialog",
            Rect(100, 800, 980, 1600),
            view(1, 0, Rect(100, 800, 980, 1600)),
            screenshot = Screenshot(byteArrayOf(1, 2, 3), 880, 800, 1f),
        ),
        window("Toast", Rect(300, 2000, 780, 2100)),
        notes = listOf("Other windows were not captured on API 33 or lower."),
    )

    @OptIn(ExperimentalComposeUiApi::class)
    private fun ImageComposeScene.click(x: Float, y: Float) {
        sendPointerEvent(PointerEventType.Press, Offset(x, y))
        sendPointerEvent(PointerEventType.Release, Offset(x, y))
        render()
    }

    @Test
    fun `FR-GUI-01 FR-LAY-03 FR-LAY-04 FR-LAY-06 NFR-REL-05 the layout screen draws even a corrupt capture, nodes can be picked by tapping the screenshot and their properties expanded`() {
        val snapshot = LayoutSnapshot.of(messyCapture(), SkiaScreenshotDecoder)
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
            // Tap around the screenshot area. Tapping the same spot twice also moves to the next candidate.
            for ((x, y) in listOf(700f to 400f, 700f to 400f, 690f to 600f, 1000f to 850f, 360f to 200f)) scene.click(x, y)
            // Click down the property panel on the right, expanding rows such as bounds and padding.
            for (y in 20..600 step 20) scene.click(1100f, y.toFloat())
        }
    }

    @Test
    fun `FR-GUI-01 FR-LAY-01 draws when there is no capture and when it failed`() {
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

    @Test
    fun `FR-LAY-07 the Composition tree draws with its options and notices, and tapping picks Composables`() {
        val composables = listOf(
            LayoutNode(
                10, 1, NodeKind.Composable, "Greeting", Rect(0, 0, 1080, 2400), key = Long.MIN_VALUE or 10,
                composable = ComposableAttributes("MainActivity.kt", 42, library = false, semanticsNodeId = 6),
            ),
            LayoutNode(
                11, 10, NodeKind.Composable, "Layout", Rect(200, 1000, 800, 1100), key = Long.MIN_VALUE or 11,
                composable = ComposableAttributes("Column.kt", 88, library = true),
            ),
            LayoutNode(12, 404, NodeKind.Composable, "Orphan", Rect(0, 0, 1, 1), key = Long.MIN_VALUE or 12, composable = ComposableAttributes()),
        )
        val withTree = messyCapture().let { it.copy(windows = listOf(it.windows[0].copy(composables = composables)) + it.windows.drop(1)) }
        val snapshot = LayoutSnapshot.of(withTree.copy(composition = CompositionStatus.Partial), SkiaScreenshotDecoder)
        val states = listOf(
            CompositionState(enabled = true),
            CompositionState(enabled = true, restart = RestartState.Restarting),
            CompositionState(enabled = true, restart = RestartState.Failed(RestartFailure.AdbFailed("device offline"))),
            CompositionState(enabled = true, recording = Message.CompositionRecordingState(false, false, "no Compose")),
        )
        for (composition in states) {
            ImageComposeScene(width = 1400, height = 900).use { scene ->
                scene.setContent {
                    MaterialTheme {
                        HostScreen(
                            state = ConnectionState.Connected(phone, app),
                            devices = listOf(phone),
                            target = phone,
                            entries = emptyList(),
                            layout = LayoutState(CaptureStatus.Idle, snapshot, composition = composition),
                            captureTimeout = 5.seconds,
                            onSelectDevice = {},
                            onClear = {},
                            onCapture = {},
                            initialFeature = Feature.Layout,
                        )
                    }
                }
                scene.render()
                for ((x, y) in listOf(700f to 600f, 700f to 600f, 360f to 200f)) scene.click(x, y)
            }
        }
    }
}
