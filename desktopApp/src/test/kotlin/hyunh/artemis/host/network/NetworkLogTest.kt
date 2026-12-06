package hyunh.artemis.host.network

import hyunh.artemis.core.HttpHeader
import hyunh.artemis.core.Message
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NetworkLogTest {
    private fun log(maxEntries: Int = MAX_ENTRIES, maxBodyBytes: Long = MAX_TOTAL_BODY_BYTES) =
        NetworkLog(maxEntries, maxBodyBytes).apply { sessionStarted("device", "com.example.app") }

    private fun NetworkLog.receiveAll(vararg messages: Message) = apply { messages.forEach(::receive) }

    private val NetworkLog.outcomes get() = snapshot().map { it.outcome }
    private val NetworkLog.ids get() = snapshot().map { it.requestId }

    @Test
    fun `FR-NET-07 응답이 아직 없는 요청은 진행 중인 행으로 바로 보인다`() {
        val entry = log().receiveAll(request(1, method = "POST")).snapshot().single()
        assertEquals("POST", entry.method)
        assertEquals(Outcome.Pending, entry.outcome)
    }

    @Test
    fun `FR-NET-07 FR-NET-10 응답은 같은 id의 요청과 짝지어 한 행이 되고 행 순서는 요청 순서다`() {
        val requestHeaders = listOf(HttpHeader("Accept", "application/json"))
        val responseHeaders = listOf(HttpHeader("Content-Type", "application/json"))
        val log = log().receiveAll(
            request(1, headers = requestHeaders, body = body("ping")),
            request(2),
            response(2, statusCode = 404),
            response(1, headers = responseHeaders, body = body("{}"), durationMs = 7),
        )

        assertEquals(listOf(1L, 2L), log.ids)
        val first = log.snapshot().first()
        assertEquals(requestHeaders, first.requestHeaders)
        assertEquals("ping", first.requestBody!!.data!!.decodeToString())
        val completed = assertIs<Outcome.Completed>(first.outcome)
        assertEquals(200, completed.statusCode)
        assertEquals(responseHeaders, completed.headers)
        assertEquals("{}", completed.body!!.data!!.decodeToString())
        assertEquals(7, completed.durationMs)
        assertEquals(404, assertIs<Outcome.Completed>(log.snapshot().last().outcome).statusCode)
    }

    @Test
    fun `FR-NET-05 실패는 사유와 함께 요청의 행에 기록한다`() {
        val log = log().receiveAll(request(1), failure(1, "UnknownHostException: nope", durationMs = 3))
        assertEquals(listOf<Outcome>(Outcome.Failed("UnknownHostException: nope", 3)), log.outcomes)
    }

    @Test
    fun `NFR-REL-05 짝이 맞지 않거나 중복된 응답과 네트워크 이벤트가 아닌 메시지는 버린다`() {
        val log = log().receiveAll(
            response(9),
            failure(9),
            request(1),
            response(1, statusCode = 200),
            response(1, statusCode = 500),
            failure(1),
            Message.Pong(1),
            Message.Unknown,
        )
        assertEquals(200, assertIs<Outcome.Completed>(log.outcomes.single()).statusCode)
    }

    @Test
    fun `NFR-REL-05 같은 id의 요청이 또 오면 앞의 행은 중단되고 응답은 뒤의 행과 짝짓는다`() {
        val log = log().receiveAll(request(1), request(1), response(1))
        assertEquals(Outcome.Interrupted, log.outcomes.first())
        assertIs<Outcome.Completed>(log.outcomes.last())
    }

    @Test
    fun `FR-NET-07 세션이 끝나면 진행 중인 행만 중단으로 바꾼다`() {
        val log = log().receiveAll(request(1), response(1), request(2))
        log.sessionEnded()
        assertIs<Outcome.Completed>(log.outcomes.first())
        assertEquals(Outcome.Interrupted, log.outcomes.last())
    }

    @Test
    fun `FR-CON-07 새 세션의 응답은 이전 세션의 요청과 짝짓지 않는다`() {
        // 앱이 다시 시작하면 id가 겹친다.
        val log = log().receiveAll(request(1))
        log.sessionEnded()
        log.sessionStarted("device", "com.example.app")
        log.receive(response(1))
        assertEquals(listOf<Outcome>(Outcome.Interrupted), log.outcomes)
    }

    @Test
    fun `FR-CON-05 FR-NET-07 같은 앱에 다시 연결하면 목록을 남긴다`() {
        val log = log().receiveAll(request(1), response(1))
        log.sessionEnded()
        log.sessionStarted("device", "com.example.app")
        log.receive(request(1))
        assertEquals(2, log.snapshot().size)
    }

    @Test
    fun `FR-CON-06 FR-NET-07 다른 앱이나 다른 기기에 연결되면 이전 목록을 비운다`() {
        val log = log().receiveAll(request(1))
        log.sessionEnded()
        log.sessionStarted("device", "com.example.other")
        assertEquals(emptyList(), log.snapshot())

        log.receive(request(2))
        log.sessionEnded()
        log.sessionStarted("tablet", "com.example.other")
        assertEquals(emptyList(), log.snapshot())

        // 같은 패키지라도 다른 사용자 공간(듀얼 앱, 업무 프로필)의 앱이면 다른 앱이다.
        log.receive(request(3))
        log.sessionEnded()
        log.sessionStarted("tablet", "com.example.other", userId = 95)
        assertEquals(emptyList(), log.snapshot())
    }

    @Test
    fun `NFR-PERF-08 NFR-REL-04 목록은 10000건까지만 남기고 오래된 것부터 버린다`() {
        val log = log()
        for (id in 1L..10_002L) log.receive(request(id))
        assertEquals(10_000, log.snapshot().size)
        assertEquals(3L, log.ids.first())
        assertEquals(10_002L, log.ids.last())

        // 버린 요청의 응답이 늦게 와도 아무 일도 없다.
        log.receive(response(1))
        assertEquals(10_000, log.snapshot().size)
        assertTrue(log.outcomes.all { it == Outcome.Pending })
    }

    @Test
    fun `NFR-REL-04 바디 합계가 상한을 넘으면 오래된 행의 바디만 버리고 행과 헤더는 남긴다`() {
        val headers = listOf(HttpHeader("Accept", "*/*"))
        val log = log(maxBodyBytes = 10).receiveAll(
            request(1, headers = headers, body = body("aaaa")),
            response(1, body = body("bbbb")),
            request(2, body = body("cccc")),
        )

        val (old, new) = log.snapshot()
        assertEquals(headers, old.requestHeaders)
        assertTrue(old.requestBody!!.discarded)
        assertEquals(4, old.requestBody!!.capturedSize)
        assertEquals(4, old.requestBody!!.totalSize)
        assertTrue(assertIs<Outcome.Completed>(old.outcome).body!!.discarded)
        assertFalse(new.requestBody!!.discarded)
    }

    @Test
    fun `NFR-REL-04 늦게 온 응답 바디도 합계에 넣고 버린 행의 바디는 합계에서 뺀다`() {
        val log = log(maxEntries = 2, maxBodyBytes = 8)
        log.receiveAll(request(1, body = body("aaaa")), request(2), request(3, body = body("cccc")))
        // 1번 행은 건수 상한으로 버려졌으므로 남은 바디는 4바이트뿐이라 4바이트를 더 담을 수 있다.
        log.receive(response(3, body = body("dddd")))
        val last = log.snapshot().last()
        assertFalse(last.requestBody!!.discarded)
        assertFalse(assertIs<Outcome.Completed>(last.outcome).body!!.discarded)

        log.receive(response(2, body = body("e")))
        assertTrue(assertIs<Outcome.Completed>(log.outcomes.first()).body!!.discarded)
        assertFalse(log.snapshot().last().requestBody!!.discarded)
    }

    @Test
    fun `FR-NET-12 비우면 목록이 비고 비우기 전 요청의 응답은 버린다`() {
        val log = log(maxBodyBytes = 8).receiveAll(request(1, body = body("aaaaaaaa")))
        log.clear()
        assertEquals(emptyList(), log.snapshot())

        log.receive(response(1))
        assertEquals(emptyList(), log.snapshot())

        // 비우기는 바디 합계도 되돌린다.
        log.receive(request(2, body = body("bbbbbbbb")))
        assertFalse(log.snapshot().single().requestBody!!.discarded)
        assertNull(log.snapshot().single().outcome.takeIf { it != Outcome.Pending })
    }
}
