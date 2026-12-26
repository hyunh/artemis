package hyunh.artemis.host.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.HttpHeader
import hyunh.artemis.core.SocketName
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.connection.ConnectionProblem
import hyunh.artemis.host.connection.ConnectionState
import hyunh.artemis.host.layout.LayoutState
import hyunh.artemis.host.network.CapturedBody
import hyunh.artemis.host.network.NetworkEntry
import hyunh.artemis.host.network.Outcome
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/**
 * Actually draws the main layout (left menu, main screen, details panel) into an offscreen scene to check for errors that
 * only show up when drawing. Screen content is not compared pixel by pixel.
 */
class HostRenderTest {
    private val phone = Device("emulator-5554", DeviceState.Online, "Pixel")
    private val tablet = Device("R5CT1234", DeviceState.Unauthorized, "Galaxy Tab")
    private val app = AppInfo("com.example.app", "1.0", 1, "1.0.0")

    private fun entries() = List(30) { i ->
        val json = """{"id":$i,"items":[1,2,3]}""".encodeToByteArray()
        NetworkEntry(
            key = i.toLong(),
            requestId = i.toLong(),
            startTimeMs = 1_000L * i,
            method = if (i % 2 == 0) "GET" else "POST",
            url = "https://api.example.com/items/$i?query=" + "x".repeat(i * 10),
            requestHeaders = listOf(HttpHeader("Authorization", "****", masked = true)),
            requestBody = null,
            outcome = when (i % 4) {
                0 -> Outcome.Completed(200, listOf(HttpHeader("Content-Type", "application/json")), CapturedBody.of(HttpBody(json, json.size.toLong(), false)), 120)
                1 -> Outcome.Failed("SocketTimeoutException: timeout", 10_000)
                2 -> Outcome.Pending
                else -> Outcome.Interrupted
            },
        )
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun ImageComposeScene.click(x: Float, y: Float) {
        sendPointerEvent(PointerEventType.Press, Offset(x, y))
        sendPointerEvent(PointerEventType.Release, Offset(x, y))
        render()
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun ImageComposeScene.drag(fromX: Float, toX: Float, y: Float) {
        sendPointerEvent(PointerEventType.Press, Offset(fromX, y))
        for (step in 1..5) sendPointerEvent(PointerEventType.Move, Offset(fromX + (toX - fromX) * step / 5, y))
        sendPointerEvent(PointerEventType.Release, Offset(toX, y))
        render()
    }

    @Test
    fun `FR-GUI-01 FR-GUI-02 FR-NET-10 the main layout draws the left menu, the request list and the details panel, and panels resize`() {
        val entries = entries()
        for ((width, height) in listOf(1440 to 860, 700 to 500)) {
            ImageComposeScene(width = width, height = height).use { scene ->
                scene.setContent {
                    MaterialTheme {
                        HostScreen(
                            state = ConnectionState.Connected(phone, app),
                            devices = listOf(phone, tablet),
                            target = phone,
                            entries = entries,
                            layout = LayoutState(),
                            captureTimeout = 5.seconds,
                            onSelectDevice = {},
                            onClear = {},
                            onCapture = {},
                            apps = listOf(SocketName("com.example.app", 0), SocketName("com.example.app", 95)),
                            targetApp = SocketName("com.example.app", 0),
                        )
                    }
                }
                scene.render()
                // Pick rows in the list so the details panel shows a request.
                for (y in listOf(140f, 170f, 200f, 230f)) scene.click(width / 2f, y)
                // Drag the border of the left menu and the details panel both ways, past their limits too.
                scene.drag(256f, 600f, 400f)
                scene.drag(400f, 0f, 400f)
                scene.drag(width - 400f, 0f, 400f)
                scene.drag(300f, width.toFloat(), 400f)
                // Open the device menu and switch to the layout feature in the left menu.
                scene.click(100f, 130f)
                scene.click(100f, 330f)
                scene.click(100f, 330f)
            }
        }
    }

    @Test
    fun `FR-GUI-03 the main layout draws in Korean and the language can be picked in the left menu`() {
        val entries = entries()
        ImageComposeScene(width = 1440, height = 860).use { scene ->
            scene.setContent {
                MaterialTheme {
                    HostScreen(
                        state = ConnectionState.Reconnecting(phone, app, ConnectionProblem.AppNotRunning),
                        devices = listOf(phone),
                        target = phone,
                        entries = entries,
                        layout = LayoutState(),
                        captureTimeout = 5.seconds,
                        onSelectDevice = {},
                        onClear = {},
                        onCapture = {},
                        language = Language.Korean,
                        onLanguageChange = {},
                        theme = Theme.Dark,
                    )
                }
            }
            scene.render()
            for (y in listOf(140f, 170f)) scene.click(720f, y)
            // Open the language menu at the bottom of the left menu and click where its items drop down. Where they land
            // depends on the font, so only drawing without errors is checked.
            scene.click(100f, 830f)
            for (y in listOf(700f, 740f, 780f, 800f)) scene.click(100f, y)
        }
    }

    @Test
    fun `the main layout is light or dark as picked`() {
        fun background(theme: Theme): Float = ImageComposeScene(width = 1200, height = 700).use { scene ->
            scene.setContent {
                HostScreen(
                    state = ConnectionState.Waiting(null),
                    devices = emptyList(),
                    target = null,
                    entries = emptyList(),
                    layout = LayoutState(),
                    captureTimeout = 5.seconds,
                    onSelectDevice = {},
                    onClear = {},
                    onCapture = {},
                    theme = theme,
                )
            }
            scene.render().toComposeImageBitmap().toPixelMap()[700, 650].luminance()
        }
        assertTrue(background(Theme.Light) > 0.9f)
        assertTrue(background(Theme.Dark) < 0.1f)
    }

    @Test
    fun `the strip under a transparent title bar takes the theme's colors and the layout starts below it`() {
        fun pixel(theme: Theme, titleBarHeight: Int, y: Int): Float = ImageComposeScene(width = 1200, height = 700).use { scene ->
            scene.setContent {
                HostScreen(
                    state = ConnectionState.Waiting(null),
                    devices = emptyList(),
                    target = null,
                    entries = emptyList(),
                    layout = LayoutState(),
                    captureTimeout = 5.seconds,
                    onSelectDevice = {},
                    onClear = {},
                    onCapture = {},
                    theme = theme,
                    titleBarHeight = titleBarHeight.dp,
                )
            }
            scene.render().toComposeImageBitmap().toPixelMap()[300, y].luminance()
        }
        // Away from the title text in the middle.
        assertTrue(pixel(Theme.Light, titleBarHeight = 28, y = 14) > 0.9f)
        assertTrue(pixel(Theme.Dark, titleBarHeight = 28, y = 14) < 0.1f)
        // The layout keeps drawing below the strip.
        assertTrue(pixel(Theme.Dark, titleBarHeight = 28, y = 650) < 0.1f)
    }

    @Test
    fun `FR-GUI-02 NFR-USE-02 the main layout draws connection guidance before the first connection`() {
        for (state in listOf(
            ConnectionState.Waiting(null),
            ConnectionState.Waiting(ConnectionProblem.DeviceSelectionRequired),
            ConnectionState.Reconnecting(phone, app, ConnectionProblem.HeartbeatTimeout),
        )) {
            ImageComposeScene(width = 1200, height = 700).use { scene ->
                scene.setContent {
                    MaterialTheme {
                        HostScreen(
                            state = state,
                            devices = emptyList(),
                            target = null,
                            entries = emptyList(),
                            layout = LayoutState(),
                            captureTimeout = 5.seconds,
                            onSelectDevice = {},
                            onClear = {},
                            onCapture = {},
                        )
                    }
                }
                scene.render()
            }
        }
    }
}
