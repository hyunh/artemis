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

    /** The rows of all groups, from top to bottom. */
    private fun rows(node: LayoutNode, window: String, density: Float, linked: LayoutNode? = null) =
        properties(node, window, density, linked).values.flatten()

    private fun List<Property>.value(name: String) = single { it.name == name }.value

    private fun List<Property>.children(name: String) = single { it.name == name }.children.map { it.name to it.value }

    private fun List<Property>.label(name: String) = single { it.name == name }.label

    @Test
    fun `FR-LAY-06 shows View attributes as names and values, with lengths in dp`() {
        val properties = rows(button, "MainActivity", density = 3f)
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
        assertEquals("16", properties.value("x"))
        assertEquals("32", properties.value("y"))
        assertEquals("100", properties.value("width"))
        assertEquals("48", properties.value("height"))
        assertEquals("com.google.android.material.button.MaterialButton", properties.value("class"))
        assertEquals("submit", properties.value("id"))
        assertEquals("INVISIBLE", properties.value("visibility"))
        assertEquals("0.5", properties.value("alpha"))
        assertEquals("#FF6200EE", properties.value("background"))
    }

    @Test
    fun `FR-LAY-06 padding, margin and bounds list their sides and expand to one row per side`() {
        val properties = rows(button, "MainActivity", density = 3f)
        assertEquals("8, 4, 8, 4", properties.value("padding"))
        assertEquals(listOf("left" to "8", "top" to "4", "right" to "8", "bottom" to "4"), properties.children("padding"))
        assertEquals("0, 2.7, 0, 2.7", properties.value("margin"))
        assertEquals(listOf("left" to "16", "top" to "32", "right" to "116", "bottom" to "80"), properties.children("bounds"))
        assertTrue(properties.filter { it.name !in setOf("padding", "margin", "bounds") }.all { it.children.isEmpty() })
    }

    @Test
    fun `FR-LAY-06 the length unit is shown on the attribute name, not on each value`() {
        val properties = rows(button, "MainActivity", density = 3f)
        val lengths = setOf("x", "y", "width", "height", "bounds", "padding", "margin")
        assertEquals(
            listOf("x (dp)", "y (dp)", "width (dp)", "height (dp)", "bounds (dp)", "padding (dp)", "margin (dp)"),
            properties.filter { it.name in lengths }.map { it.label },
        )
        assertEquals(listOf("left (dp)", "top (dp)", "right (dp)", "bottom (dp)"), properties.single { it.name == "padding" }.children.map { it.label })
        assertEquals("name", properties.label("name"))
        assertEquals("alpha", properties.label("alpha"))
        assertTrue(properties.flatMap { listOf(it) + it.children }.none { it.value.endsWith("dp") || it.value.endsWith("px") })
    }

    @Test
    fun `FR-LAY-06 missing attributes show as absent and lengths are in px when density is unknown`() {
        val bare = button.copy(view = button.view!!.copy(resourceId = null, margin = null, background = null))
        val properties = rows(bare, "Main", density = 0f)
        assertEquals("—", properties.value("id"))
        assertEquals("—", properties.value("background"))
        // A View whose layout params have no margins has no margin row.
        assertTrue(properties.none { it.name == "margin" })
        assertEquals("48", properties.value("x"))
        assertEquals("x (px)", properties.label("x"))
        assertEquals("24, 12, 24, 12", properties.value("padding"))
        assertEquals("padding (px)", properties.label("padding"))
        assertEquals("x (px)", rows(bare, "Main", Float.NaN).label("x"))
    }

    @Test
    fun `FR-LAY-08 shows semantics of Compose nodes`() {
        val properties = rows(text, "Main", density = 2f)
        assertEquals("Compose", properties.value("kind"))
        assertEquals("Confirm, OK", properties.value("text"))
        assertEquals(listOf("[0]" to "Confirm", "[1]" to "OK"), properties.children("text"))
        assertEquals("—", properties.value("contentDescription"))
        assertEquals("confirm", properties.value("testTag"))
        assertEquals("Button", properties.value("role"))
        assertEquals("true", properties.value("Disabled"))
        assertTrue(properties.none { it.name == "class" })
        assertEquals("Hi", rows(text.copy(semantics = SemanticsAttributes(text = listOf("Hi"))), "Main", 2f).value("text"))
    }

    @Test
    fun `FR-LAY-06 FR-LAY-08 attributes are grouped, leaving out groups the node has no attributes for`() {
        val view = properties(button, "Main", density = 3f)
        assertEquals(listOf(PropertyGroup.Element, PropertyGroup.Bounds, PropertyGroup.View), view.keys.toList())
        assertEquals(listOf("name", "kind", "window"), view.getValue(PropertyGroup.Element).map { it.name })
        assertEquals(listOf("x", "y", "width", "height", "bounds"), view.getValue(PropertyGroup.Bounds).map { it.name })
        val compose = properties(text, "Main", density = 3f)
        assertEquals(listOf(PropertyGroup.Element, PropertyGroup.Bounds, PropertyGroup.Semantics), compose.keys.toList())
    }

    @Test
    fun `FR-LAY-06 only a solid color has a color sample`() {
        assertEquals(0xFF6200EE.toInt(), solidColor("#FF6200EE"))
        assertEquals(0, solidColor("#00000000"))
        for (other in listOf("RippleDrawable", "—", "", "#FF6200E", "#GG6200EE", "#checkout")) assertEquals(null, solidColor(other), other)
    }

    @Test
    fun `FR-LAY-06 values are told apart by type, for their color`() {
        val types = rows(button.copy(view = button.view!!.copy(resourceId = null)), "Main", density = 3f).associate { it.name to valueType(it.value) }
        for (name in listOf("x", "width", "bounds", "padding", "margin", "alpha")) assertEquals(ValueType.Number, types[name], name)
        for (name in listOf("name", "kind", "class", "background")) assertEquals(ValueType.Text, types[name], name)
        assertEquals(ValueType.Literal, types["visibility"])
        assertEquals(ValueType.Absent, types["id"])
        assertEquals(ValueType.Number, valueType("-1.5"))
        assertEquals(ValueType.Literal, valueType("false"))
        for (text in listOf("", "12,000 won", "1.2.3", "Hello, 12")) assertEquals(ValueType.Text, valueType(text), text)
    }

    @Test
    fun `NFR-REL-05 absurd coordinates are shown without overflow`() {
        val huge = button.copy(bounds = Rect(Int.MIN_VALUE, 0, Int.MAX_VALUE, 1))
        assertEquals("4294967295", rows(huge, "Main", 0f).value("width"))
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
        val properties = rows(greeting, "MainActivity", 2f, linked)
        assertEquals("Composable", properties.value("kind"))
        assertEquals("MainActivity.kt:42", properties.value("callSite"))
        assertEquals("false", properties.value("library"))
        assertEquals("Hi", properties.value("text"))

        val library = greeting.copy(composable = ComposableAttributes(file = null, library = true))
        val bare = rows(library, "MainActivity", 2f)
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
