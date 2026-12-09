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

    private fun List<PropertySection>.value(section: String, name: String) =
        single { it.title == section }.rows.filter { it.first == name }.map { it.second }

    @Test
    fun `FR-LAY-06 shows View properties in px and dp`() {
        val sections = propertySections(button, "MainActivity", density = 3f)
        assertEquals(listOf("노드", "위치와 크기", "View"), sections.map { it.title })
        assertEquals(listOf("48, 96px (16, 32dp)"), sections.value("위치와 크기", "x, y"))
        assertEquals(listOf("300 × 144px (100 × 48dp)"), sections.value("위치와 크기", "너비 × 높이"))
        assertEquals(listOf("com.google.android.material.button.MaterialButton"), sections.value("View", "클래스"))
        assertEquals(listOf("submit"), sections.value("View", "id"))
        assertEquals(listOf("24, 12, 24, 12px (8, 4, 8, 4dp)"), sections.value("View", "padding (좌, 상, 우, 하)"))
        assertEquals(listOf("0, 8, 0, 8px (0, 2.7, 0, 2.7dp)"), sections.value("View", "margin (좌, 상, 우, 하)"))
        assertEquals(listOf("INVISIBLE"), sections.value("View", "visibility"))
        assertEquals(listOf("0.5"), sections.value("View", "alpha"))
        assertEquals(listOf("#FF6200EE"), sections.value("View", "background"))
        assertEquals(listOf("MainActivity"), sections.value("노드", "창"))
    }

    @Test
    fun `FR-LAY-06 missing properties show as absent and only px is shown when density is unknown`() {
        val bare = button.copy(view = button.view!!.copy(resourceId = null, margin = null, background = null))
        val sections = propertySections(bare, "Main", density = 0f)
        assertEquals(listOf("없음"), sections.value("View", "id"))
        assertEquals(listOf("해당 없음"), sections.value("View", "margin (좌, 상, 우, 하)"))
        assertEquals(listOf("없음"), sections.value("View", "background"))
        assertEquals(listOf("48, 96px"), sections.value("위치와 크기", "x, y"))
        assertEquals(listOf("48, 96px"), propertySections(bare, "Main", Float.NaN).value("위치와 크기", "x, y"))
    }

    @Test
    fun `FR-LAY-08 shows semantics of Compose nodes`() {
        val sections = propertySections(text, "Main", density = 2f)
        assertEquals(listOf("노드", "위치와 크기", "Semantics"), sections.map { it.title })
        assertEquals(listOf("Confirm", "OK"), sections.value("Semantics", "text"))
        assertEquals(listOf("없음"), sections.value("Semantics", "contentDescription"))
        assertEquals(listOf("confirm"), sections.value("Semantics", "testTag"))
        assertEquals(listOf("Button"), sections.value("Semantics", "role"))
        assertEquals(listOf("true"), sections.value("Semantics", "Disabled"))
    }

    @Test
    fun `NFR-REL-05 absurd coordinates are shown without overflow`() {
        val huge = button.copy(bounds = Rect(Int.MIN_VALUE, 0, Int.MAX_VALUE, 1))
        assertEquals(listOf("4294967295 × 1px"), propertySections(huge, "Main", 0f).value("위치와 크기", "너비 × 높이"))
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
        val timedOut = CaptureFailure.TimedOut.toMessage(5.seconds)
        assertEquals("앱이 5초 안에 캡처를 보내지 않았습니다.", timedOut.cause)
        assertTrue("백그라운드" in timedOut.action)
        assertTrue("백그라운드" in CaptureFailure.Disconnected.toMessage(5.seconds).action)
        assertTrue("연결되어 있지 않아" in CaptureFailure.NotConnected.toMessage(5.seconds).cause)
        assertTrue("no screen" in CaptureFailure.Rejected("no screen").toMessage(5.seconds).cause)
        assertTrue("boom" in CaptureFailure.Unreadable("boom").toMessage(5.seconds).cause)
        assertEquals("앱이 0.5초 안에 캡처를 보내지 않았습니다.", CaptureFailure.TimedOut.toMessage(500.milliseconds).cause)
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
    fun `FR-LAY-07 a Composable shows its call site, who called it and the semantics of what it draws`() {
        val sections = propertySections(greeting, "MainActivity", 2f, linked).associate { it.title to it.rows.toMap() }

        assertEquals("Composable", sections.getValue("노드")["종류"])
        assertEquals("MainActivity.kt:42", sections.getValue("Composable")["호출 위치"])
        assertEquals("앱", sections.getValue("Composable")["호출한 코드"])
        assertEquals("Hi", sections.getValue("Semantics (이 Composable이 그리는 요소)")["text"])

        val library = greeting.copy(composable = ComposableAttributes(file = null, library = true))
        val bare = propertySections(library, "MainActivity", 2f).associate { it.title to it.rows.toMap() }
        assertEquals("알 수 없음", bare.getValue("Composable")["호출 위치"])
        assertEquals("Compose 라이브러리", bare.getValue("Composable")["호출한 코드"])
        assertTrue(bare.keys.none { it.startsWith("Semantics") })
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
            compositionNotice(LayoutState(snapshot = status?.let { LayoutSnapshot.of(capture.copy(composition = it), { _, _ -> null }) }, composition = composition))

        assertEquals(null, notice(CompositionStatus.NotRecorded, CompositionState(enabled = false)), "nothing while off")
        assertEquals(null, notice(CompositionStatus.Recorded))
        assertEquals(null, notice(null))
        assertTrue(notice(CompositionStatus.NotRecorded)!!.offersRestart)
        assertTrue(notice(CompositionStatus.Partial)!!.offersRestart)
        assertTrue(!notice(CompositionStatus.Unspecified)!!.offersRestart)
        assertTrue(notice(CompositionStatus.Unspecified)!!.text.contains("SDK"))

        val refused = CompositionState(enabled = true, recording = Message.CompositionRecordingState(false, false, "앱에 Compose가 없다"))
        assertTrue(notice(CompositionStatus.NoCompose, refused)!!.text.contains("앱에 Compose가 없다"))
        val failed = CompositionState(enabled = true, restart = RestartState.Failed(RestartFailure.AdbFailed("device offline")))
        assertTrue(notice(CompositionStatus.Recorded, failed)!!.text.contains("device offline"))
        assertTrue(!notice(CompositionStatus.NotRecorded, CompositionState(enabled = true, restart = RestartState.Restarting))!!.offersRestart)
    }
}
