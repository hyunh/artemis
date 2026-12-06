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
    fun `FR-NET-08 행은 메서드 URL 상태 코드 소요 시간 응답 크기를 요약한다`() {
        assertEquals(
            RowSummary("01:02:03.004", "GET", "https://api.example.com/a", "201", "1.23 s", "1.5 KB"),
            entry(completed(captured(1_536))).summary(ZoneOffset.UTC),
        )
        assertEquals("—", entry(completed(null)).summary(ZoneOffset.UTC).size)
    }

    @Test
    fun `FR-NET-08 FR-NET-05 진행 중과 실패와 중단은 서로 다르게 표시한다`() {
        fun columns(outcome: Outcome) = entry(outcome).summary(ZoneOffset.UTC).let { Triple(it.status, it.duration, it.size) }
        assertEquals(Triple("진행 중", "—", "—"), columns(Outcome.Pending))
        assertEquals(Triple("실패", "10.00 s", "—"), columns(Outcome.Failed("timeout", 10_000)))
        assertEquals(Triple("중단", "—", "—"), columns(Outcome.Interrupted))
        assertContains(Outcome.Failed("SocketTimeoutException: timeout", 1).explanation!!, "SocketTimeoutException: timeout")
        assertContains(Outcome.Interrupted.explanation!!, "연결이 끊겼습니다")
        assertNull(completed(null).explanation)
    }

    @Test
    fun `FR-NET-08 소요 시간과 크기는 읽기 쉬운 단위로 바꾼다`() {
        assertEquals(listOf("0 ms", "999 ms", "1.00 s", "59.99 s", "1m 05s", "—"), listOf(0L, 999, 1_000, 59_990, 65_000, -1).map(::durationText))
        assertEquals(listOf("0 B", "1023 B", "1.0 KB", "244.1 KB", "1.0 MB"), listOf(0L, 1_023, 1_024, 250_000, 1_048_576).map(::byteText))
    }

    @Test
    fun `FR-NET-04 FR-NET-08 응답 크기는 받은 크기가 아니라 원래 크기다`() {
        assertEquals("2.0 KB", captured(10, totalSize = 2_048, truncated = true).sizeText)
        assertEquals("≥ 10 B", captured(10, totalSize = HttpBody.UNKNOWN_SIZE, truncated = true).sizeText)
        assertEquals("10 B", captured(10, totalSize = HttpBody.UNKNOWN_SIZE).sizeText)
    }

    @Test
    fun `FR-NET-04 내용 없이 온 바디는 받지 못했다고 알리고 크기를 지어내지 않는다`() {
        val unknown = captured(0, totalSize = HttpBody.UNKNOWN_SIZE, truncated = true)
        assertEquals("알 수 없음", unknown.sizeText)
        val notes = bodyNotes(captured(0, totalSize = 2_048, truncated = true), BodyContent.NotCaptured, null)
        assertEquals("2.0 KB", notes.first())
        assertEquals(2, notes.size)
        assertContains(notes.last(), "내용을 받지 못했습니다")
    }

    @Test
    fun `FR-NET-10 SDK가 크기만 보낸 바이너리 바디는 받지 못했다고 하지 않고 이유를 알린다`() {
        val headers = listOf(HttpHeader("Content-Type", "image/png"))
        val sizeOnly = captured(0, totalSize = 1_032, truncated = true)

        val content = bodyContent(sizeOnly, headers)
        assertEquals(BodyContent.SizeOnly("image/png"), content)
        val notes = bodyNotes(sizeOnly, content, "image/png")
        assertEquals("1.0 KB · image/png", notes.first())
        assertContains(notes.last(), "크기만 받습니다")
        // 텍스트 형식인데 내용이 없으면 여전히 받지 못한 것이다.
        assertEquals(BodyContent.NotCaptured, bodyContent(sizeOnly, listOf(HttpHeader("Content-Type", "application/json"))))
        assertEquals(BodyContent.SizeOnly("multipart/form-data"), bodyContent(sizeOnly, listOf(HttpHeader("Content-Type", "multipart/form-data; boundary=x"))))
    }

    @Test
    fun `NFR-REL-05 말이 안 되는 시각이 와도 표시에 실패하지 않는다`() {
        timeText(Long.MAX_VALUE, ZoneOffset.UTC)
        timeText(Long.MIN_VALUE, ZoneOffset.UTC)
    }

    @Test
    fun `FR-NET-04 잘린 바디는 전체 크기와 받은 크기를 알린다`() {
        val text = BodyContent.Text("abc", TextKind.Plain)
        assertEquals(
            listOf("2.0 KB · text/plain", "잘림: 전체 2.0 KB 중 앞 3 B만 받았습니다."),
            bodyNotes(captured(3, totalSize = 2_048, truncated = true), text, "text/plain"),
        )
        // 길이를 모르면 잘렸다고 단정하지 않는다. 앱이 EOF 전에 닫았을 뿐 다 받았을 수도 있다.
        val unknown = bodyNotes(captured(3, totalSize = HttpBody.UNKNOWN_SIZE, truncated = true), text, null)[1]
        assertTrue(unknown.startsWith("앞 3 B까지 받았습니다.") && "모릅니다" in unknown && "잘림" !in unknown, unknown)
        assertEquals(listOf("3 B"), bodyNotes(captured(3), text, null))
    }

    @Test
    fun `FR-NET-10 FR-NET-11 내용을 그대로 보일 수 없는 바디는 크기와 종류와 이유를 알린다`() {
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
    fun `FR-NET-07 FR-GUI-02 한 번 연결됐거나 목록이 있으면 네트워크 화면을 보이고 그 전에는 연결 안내를 보인다`() {
        val device = Device("emulator-5554", DeviceState.Online, "Pixel")
        val app = AppInfo("com.example.app", "1.0", 1, "0.1.0")
        val waiting = ConnectionState.Waiting(ConnectionProblem.NoDevice)
        assertFalse(showsNetworkScreen(waiting, hasEntries = false))
        assertTrue(showsNetworkScreen(waiting, hasEntries = true))
        assertTrue(showsNetworkScreen(ConnectionState.Connected(device, app), hasEntries = false))
        assertTrue(showsNetworkScreen(ConnectionState.Reconnecting(device, app, ConnectionProblem.AppNotRunning), hasEntries = false))
    }

    @Test
    fun `FR-NET-09 필터로 거른 때에는 전체 건수도 함께 보인다`() {
        assertEquals("3건", countText(3, 3, filtered = false))
        assertEquals("1 / 3건", countText(1, 3, filtered = true))
    }
}
