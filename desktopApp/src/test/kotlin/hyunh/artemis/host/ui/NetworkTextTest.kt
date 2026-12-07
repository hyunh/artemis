package hyunh.artemis.host.ui

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.HttpHeader
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.connection.ConnectionProblem
import hyunh.artemis.host.connection.ConnectionState
import hyunh.artemis.host.network.BodyContent
import hyunh.artemis.host.network.CapturedBody
import hyunh.artemis.host.network.bodyContent
import hyunh.artemis.host.network.NetworkEntry
import hyunh.artemis.host.network.Outcome
import hyunh.artemis.host.network.TextKind
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NetworkTextTest {
    private fun entry(outcome: Outcome) =
        NetworkEntry(1, 1, startTimeMs = 3_723_004, "GET", "https://api.example.com/a", emptyList(), null, outcome)

    private fun captured(size: Int, totalSize: Long = size.toLong(), truncated: Boolean = false) =
        CapturedBody.of(HttpBody(ByteArray(size), totalSize, truncated))

    private fun completed(body: CapturedBody?) = Outcome.Completed(201, emptyList(), body, durationMs = 1_234)

    @Test
    fun `FR-NET-08 a row summarizes method, URL, status code, duration and response size`() {
        assertEquals(
            RowSummary("01:02:03.004", "GET", "https://api.example.com/a", "201", "1.23 s", "1.5 KB"),
            entry(completed(captured(1_536))).summary(ZoneOffset.UTC),
        )
        assertEquals("—", entry(completed(null)).summary(ZoneOffset.UTC).size)
    }

    @Test
    fun `FR-NET-08 FR-NET-05 pending, failed and interrupted are shown differently`() {
        fun columns(outcome: Outcome) = entry(outcome).summary(ZoneOffset.UTC).let { Triple(it.status, it.duration, it.size) }
        assertEquals(Triple("진행 중", "—", "—"), columns(Outcome.Pending))
        assertEquals(Triple("실패", "10.00 s", "—"), columns(Outcome.Failed("timeout", 10_000)))
        assertEquals(Triple("중단", "—", "—"), columns(Outcome.Interrupted))
        assertContains(Outcome.Failed("SocketTimeoutException: timeout", 1).explanation!!, "SocketTimeoutException: timeout")
        assertContains(Outcome.Interrupted.explanation!!, "연결이 끊겼습니다")
        assertNull(completed(null).explanation)
    }

    @Test
    fun `FR-NET-08 duration and size are converted to readable units`() {
        assertEquals(listOf("0 ms", "999 ms", "1.00 s", "59.99 s", "1m 05s", "—"), listOf(0L, 999, 1_000, 59_990, 65_000, -1).map(::durationText))
        assertEquals(listOf("0 B", "1023 B", "1.0 KB", "244.1 KB", "1.0 MB"), listOf(0L, 1_023, 1_024, 250_000, 1_048_576).map(::byteText))
    }

    @Test
    fun `FR-NET-04 FR-NET-08 response size is the original size, not the received size`() {
        assertEquals("2.0 KB", captured(10, totalSize = 2_048, truncated = true).sizeText)
        assertEquals("≥ 10 B", captured(10, totalSize = HttpBody.UNKNOWN_SIZE, truncated = true).sizeText)
        assertEquals("10 B", captured(10, totalSize = HttpBody.UNKNOWN_SIZE).sizeText)
    }

    @Test
    fun `FR-NET-04 a body that arrived without content is reported as not received without inventing a size`() {
        val unknown = captured(0, totalSize = HttpBody.UNKNOWN_SIZE, truncated = true)
        assertEquals("알 수 없음", unknown.sizeText)
        val notes = bodyNotes(captured(0, totalSize = 2_048, truncated = true), BodyContent.NotCaptured, null)
        assertEquals("2.0 KB", notes.first())
        assertEquals(2, notes.size)
        assertContains(notes.last(), "내용을 받지 못했습니다")
    }

    @Test
    fun `FR-NET-10 a binary body for which the SDK sent only the size gives the reason instead of saying it was not received`() {
        val headers = listOf(HttpHeader("Content-Type", "image/png"))
        val sizeOnly = captured(0, totalSize = 1_032, truncated = true)

        val content = bodyContent(sizeOnly, headers)
        assertEquals(BodyContent.SizeOnly("image/png"), content)
        val notes = bodyNotes(sizeOnly, content, "image/png")
        assertEquals("1.0 KB · image/png", notes.first())
        assertContains(notes.last(), "크기만 받습니다")
        // A text format with no content is still not received.
        assertEquals(BodyContent.NotCaptured, bodyContent(sizeOnly, listOf(HttpHeader("Content-Type", "application/json"))))
        assertEquals(BodyContent.SizeOnly("multipart/form-data"), bodyContent(sizeOnly, listOf(HttpHeader("Content-Type", "multipart/form-data; boundary=x"))))
    }

    @Test
    fun `NFR-REL-05 nonsensical timestamps do not break the display`() {
        timeText(Long.MAX_VALUE, ZoneOffset.UTC)
        timeText(Long.MIN_VALUE, ZoneOffset.UTC)
    }

    @Test
    fun `FR-NET-04 a truncated body reports the total size and the received size`() {
        val text = BodyContent.Text("abc", TextKind.Plain)
        assertEquals(
            listOf("2.0 KB · text/plain", "잘림: 전체 2.0 KB 중 앞 3 B만 받았습니다."),
            bodyNotes(captured(3, totalSize = 2_048, truncated = true), text, "text/plain"),
        )
        // With unknown length, do not claim truncation. The app may just have closed before EOF after receiving it all.
        val unknown = bodyNotes(captured(3, totalSize = HttpBody.UNKNOWN_SIZE, truncated = true), text, null)[1]
        assertTrue(unknown.startsWith("앞 3 B까지 받았습니다.") && "모릅니다" in unknown && "잘림" !in unknown, unknown)
        assertEquals(listOf("3 B"), bodyNotes(captured(3), text, null))
    }

    @Test
    fun `FR-NET-10 FR-NET-11 a body whose content cannot be shown as is reports size, kind and reason`() {
        assertEquals(listOf("바디 없음"), bodyNotes(null, BodyContent.None, null))
        assertContains(bodyNotes(captured(0), BodyContent.Empty, null), "빈 바디")
        val binary = bodyNotes(captured(2_048), BodyContent.Binary("image/png"), "image/png")
        assertEquals("2.0 KB · image/png", binary.first())
        assertContains(binary.last(), "텍스트가 아니어서")
        assertContains(bodyNotes(captured(5).discard(), BodyContent.Discarded, null).last(), "메모리 상한")
        assertContains(bodyNotes(captured(5), BodyContent.Text("{", TextKind.InvalidJson), null).last(), "올바르지 않아")
        assertContains(bodyNotes(captured(5), BodyContent.Text("[", TextKind.UnformattedJson), null).last(), "복잡해")
    }

    @Test
    fun `FR-NET-07 FR-GUI-02 shows the network screen once connected or when there is a list, and connection guidance before that`() {
        val device = Device("emulator-5554", DeviceState.Online, "Pixel")
        val app = AppInfo("com.example.app", "1.0", 1, "0.1.0")
        val waiting = ConnectionState.Waiting(ConnectionProblem.NoDevice)
        assertFalse(showsNetworkScreen(waiting, hasEntries = false))
        assertTrue(showsNetworkScreen(waiting, hasEntries = true))
        assertTrue(showsNetworkScreen(ConnectionState.Connected(device, app), hasEntries = false))
        assertTrue(showsNetworkScreen(ConnectionState.Reconnecting(device, app, ConnectionProblem.AppNotRunning), hasEntries = false))
    }

    @Test
    fun `FR-NET-09 shows the total count too when filtered`() {
        assertEquals("3건", countText(3, 3, filtered = false))
        assertEquals("1 / 3건", countText(1, 3, filtered = true))
    }
}
