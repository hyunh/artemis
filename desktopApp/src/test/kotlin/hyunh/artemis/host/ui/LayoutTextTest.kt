package hyunh.artemis.host.ui

import hyunh.artemis.core.ComposableAttributes
import hyunh.artemis.core.CompositionStatus
import hyunh.artemis.core.Insets
import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.Message
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.Rect
import hyunh.artemis.core.SemanticsAttributes
import hyunh.artemis.core.ViewAttributes
import hyunh.artemis.core.Visibility
import hyunh.artemis.host.layout.CaptureFailure
import hyunh.artemis.host.layout.CompositionState
import hyunh.artemis.host.layout.LayoutSnapshot
import hyunh.artemis.host.layout.LayoutState
import hyunh.artemis.host.layout.RestartFailure
import hyunh.artemis.host.layout.RestartState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class LayoutTextTest {
    private val button = LayoutNode(
        id = 3,
        parentId = 1,
        kind = NodeKind.View,
        name = "MaterialButton",
        bounds = Rect(48, 96, 348, 240),
        view = ViewAttributes(
            className = "com.google.android.material.button.MaterialButton",
            resourceId = "submit",
            padding = Insets(24, 12, 24, 12),
            margin = Insets(0, 8, 0, 8),
            visibility = Visibility.Invisible,
            alpha = 0.5f,
            background = "#FF6200EE",
        ),
    )

    private val text = LayoutNode(
        id = 7,
        parentId = 5,
        kind = NodeKind.Compose,
        name = "Button",
        bounds = Rect(0, 0, 100, 50),
        semantics = SemanticsAttributes(
            text = listOf("Confirm", "OK"),
            contentDescription = null,
            testTag = "confirm",
            role = "Button",
            properties = listOf("Disabled" to "true"),
        ),
    )

    private fun List<Property>.value(name: String) = single { it.name == name }.value

    private fun List<Property>.children(name: String) = single { it.name == name }.children.map { it.name to it.value }

    @Test
    fun `FR-LAY-06 shows View attributes as names and values, with lengths in dp`() {
        val properties = properties(button, "MainActivity", density = 3f)
        assertEquals(
            listOf(
                "name", "kind", "window", "x", "y", "width", "height", "bounds",
                "class", "id", "padding", "margin", "visibility", "alpha", "background",
            ),
            properties.map { it.name },
        )
        assertEquals("MaterialButton", properties.value("name"))
        assertEquals("View", properties.value("kind"))
        assertEquals("MainActivity", properties.value("window"))
        assertEquals("16dp", properties.value("x"))
        assertEquals("32dp", properties.value("y"))
        assertEquals("100dp", properties.value("width"))
        assertEquals("48dp", properties.value("height"))
        assertEquals("com.google.android.material.button.MaterialButton", properties.value("class"))
        assertEquals("submit", properties.value("id"))
        assertEquals("INVISIBLE", properties.value("visibility"))
        assertEquals("0.5", properties.value("alpha"))
        assertEquals("#FF6200EE", properties.value("background"))
    }

    @Test
    fun `FR-LAY-06 padding, margin and bounds list their sides and expand to one row per side`() {
        val properties = properties(button, "MainActivity", density = 3f)
        assertEquals("8dp, 4dp, 8dp, 4dp", properties.value("padding"))
        assertEquals(listOf("left" to "8dp", "top" to "4dp", "right" to "8dp", "bottom" to "4dp"), properties.children("padding"))
        assertEquals("0dp, 2.7dp, 0dp, 2.7dp", properties.value("margin"))
        assertEquals(listOf("left" to "16dp", "top" to "32dp", "right" to "116dp", "bottom" to "80dp"), properties.children("bounds"))
        assertTrue(properties.filter { it.name !in setOf("padding", "margin", "bounds") }.all { it.children.isEmpty() })
    }

    @Test
    fun `FR-LAY-06 missing attributes show as absent and lengths are in px when density is unknown`() {
        val bare = button.copy(view = button.view!!.copy(resourceId = null, margin = null, background = null))
        val properties = properties(bare, "Main", density = 0f)
        assertEquals("—", properties.value("id"))
        assertEquals("—", properties.value("background"))
        // A View whose layout params have no margins has no margin row.
        assertTrue(properties.none { it.name == "margin" })
        assertEquals("48px", properties.value("x"))
        assertEquals("24px, 12px, 24px, 12px", properties.value("padding"))
        assertEquals("48px", properties(bare, "Main", Float.NaN).value("x"))
    }

    @Test
    fun `FR-LAY-08 shows semantics of Compose nodes`() {
        val properties = properties(text, "Main", density = 2f)
        assertEquals("Compose", properties.value("kind"))
        assertEquals("Confirm, OK", properties.value("text"))
        assertEquals(listOf("[0]" to "Confirm", "[1]" to "OK"), properties.children("text"))
        assertEquals("—", properties.value("contentDescription"))
        assertEquals("confirm", properties.value("testTag"))
        assertEquals("Button", properties.value("role"))
        assertEquals("true", properties.value("Disabled"))
        assertTrue(properties.none { it.name == "class" })
        assertEquals("Hi", properties(text.copy(semantics = SemanticsAttributes(text = listOf("Hi"))), "Main", 2f).value("text"))
    }

    @Test
    fun `NFR-REL-05 absurd coordinates are shown without overflow`() {
        val huge = button.copy(bounds = Rect(Int.MIN_VALUE, 0, Int.MAX_VALUE, 1))
        assertEquals("4294967295px", properties(huge, "Main", 0f).value("width"))
    }

    @Test
    fun `FR-LAY-05 FR-LAY-08 tree row names get the id, testTag or text appended`() {
        assertEquals("MaterialButton #submit", nodeLabel(button))
        assertEquals("Button [confirm]", nodeLabel(text))
        assertEquals("Button \"Confirm\"", nodeLabel(text.copy(semantics = text.semantics!!.copy(testTag = null))))
        assertEquals("Node", nodeLabel(text.copy(name = "Node", semantics = SemanticsAttributes())))
    }

    @Test
    fun `FR-LAY-01 timeouts and disconnects explain that the app may be frozen in the background`() {
        val en = EnglishStrings
        val timedOut = en.captureFailure(CaptureFailure.TimedOut, 5.seconds)
        assertEquals("The app did not send the capture within 5 seconds.", timedOut.cause)
        assertTrue("background" in timedOut.action)
        assertTrue("background" in en.captureFailure(CaptureFailure.Disconnected, 5.seconds).action)
        assertTrue("not connected" in en.captureFailure(CaptureFailure.NotConnected, 5.seconds).cause)
        assertTrue("no screen" in en.captureFailure(CaptureFailure.Rejected("no screen"), 5.seconds).cause)
        assertTrue("boom" in en.captureFailure(CaptureFailure.Unreadable("boom"), 5.seconds).cause)
        assertEquals("The app did not send the capture within 0.5 seconds.", en.captureFailure(CaptureFailure.TimedOut, 500.milliseconds).cause)
        assertEquals("앱이 5초 안에 캡처를 보내지 않았습니다.", KoreanStrings.captureFailure(CaptureFailure.TimedOut, 5.seconds).cause)
    }

    @Test
    fun `FR-LAY-06 dp is written to one decimal place`() {
        assertEquals("16", dpText(16f))
        assertEquals("2.7", dpText(8f / 3f))
        assertEquals("-1.5", dpText(-1.5f))
        assertEquals("0", dpText(0f))
    }

    private val greeting = LayoutNode(
        id = 10, parentId = 1, kind = NodeKind.Composable, name = "Greeting", bounds = Rect(0, 0, 100, 50),
        composable = ComposableAttributes("MainActivity.kt", 42, library = false, semanticsNodeId = 4),
    )
    private val linked = LayoutNode(4, 1, NodeKind.Compose, "Node", Rect(0, 0, 100, 50), semantics = SemanticsAttributes(text = listOf("Hi")))

    @Test
    fun `FR-LAY-07 a Composable shows its call site, whether a library called it and the semantics of what it draws`() {
        val properties = properties(greeting, "MainActivity", 2f, linked)
        assertEquals("Composable", properties.value("kind"))
        assertEquals("MainActivity.kt:42", properties.value("callSite"))
        assertEquals("false", properties.value("library"))
        assertEquals("Hi", properties.value("text"))

        val library = greeting.copy(composable = ComposableAttributes(file = null, library = true))
        val bare = properties(library, "MainActivity", 2f)
        assertEquals("—", bare.value("callSite"))
        assertEquals("true", bare.value("library"))
        assertTrue(bare.none { it.name == "text" })
    }

    @Test
    fun `FR-LAY-07 a Composable row gets the text of the semantics node it draws`() {
        assertEquals("Greeting \"Hi\"", nodeLabel(greeting, linked))
        assertEquals("Greeting", nodeLabel(greeting))
    }

    @Test
    fun `FR-LAY-07 screens created before turning it on are explained with a restart, other cases with their reason`() {
        val capture = Message.LayoutCapture(1, 0, 1f, emptyList())
        fun notice(status: CompositionStatus?, composition: CompositionState = CompositionState(enabled = true)) =
            EnglishStrings.compositionNotice(LayoutState(snapshot = status?.let { LayoutSnapshot.of(capture.copy(composition = it), { _, _ -> null }) }, composition = composition))

        assertEquals(null, notice(CompositionStatus.NotRecorded, CompositionState(enabled = false)), "nothing while off")
        assertEquals(null, notice(CompositionStatus.Recorded))
        assertEquals(null, notice(null))
        assertTrue(notice(CompositionStatus.NotRecorded)!!.offersRestart)
        assertTrue(notice(CompositionStatus.Partial)!!.offersRestart)
        assertTrue(!notice(CompositionStatus.Unspecified)!!.offersRestart)
        assertTrue(notice(CompositionStatus.Unspecified)!!.text.contains("SDK"))

        val refused = CompositionState(enabled = true, recording = Message.CompositionRecordingState(false, false, "The app has no Compose"))
        assertTrue(notice(CompositionStatus.NoCompose, refused)!!.text.contains("The app has no Compose"))
        val failed = CompositionState(enabled = true, restart = RestartState.Failed(RestartFailure.AdbFailed("device offline")))
        assertTrue(notice(CompositionStatus.Recorded, failed)!!.text.contains("device offline"))
        assertTrue(!notice(CompositionStatus.NotRecorded, CompositionState(enabled = true, restart = RestartState.Restarting))!!.offersRestart)
    }
}
