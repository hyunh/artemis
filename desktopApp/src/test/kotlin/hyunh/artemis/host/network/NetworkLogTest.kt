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
    fun `FR-NET-07 a request without a response yet shows right away as a pending row`() {
        val entry = log().receiveAll(request(1, method = "POST")).snapshot().single()
        assertEquals("POST", entry.method)
        assertEquals(Outcome.Pending, entry.outcome)
    }

    @Test
    fun `FR-NET-07 FR-NET-10 a response pairs with the request of the same id into one row and rows follow request order`() {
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
    fun `FR-NET-05 a failure is recorded with its reason on the request row`() {
        val log = log().receiveAll(request(1), failure(1, "UnknownHostException: nope", durationMs = 3))
        assertEquals(listOf<Outcome>(Outcome.Failed("UnknownHostException: nope", 3)), log.outcomes)
    }

    @Test
    fun `NFR-REL-05 drops unmatched or duplicate responses and messages that are not network events`() {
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
    fun `NFR-REL-05 a repeated request id interrupts the earlier row and the response pairs with the later one`() {
        val log = log().receiveAll(request(1), request(1), response(1))
        assertEquals(Outcome.Interrupted, log.outcomes.first())
        assertIs<Outcome.Completed>(log.outcomes.last())
    }

    @Test
    fun `FR-NET-07 session end turns only pending rows into interrupted`() {
        val log = log().receiveAll(request(1), response(1), request(2))
        log.sessionEnded()
        assertIs<Outcome.Completed>(log.outcomes.first())
        assertEquals(Outcome.Interrupted, log.outcomes.last())
    }

    @Test
    fun `FR-CON-07 responses in a new session do not pair with requests from the previous session`() {
        // Ids overlap when the app restarts.
        val log = log().receiveAll(request(1))
        log.sessionEnded()
        log.sessionStarted("device", "com.example.app")
        log.receive(response(1))
        assertEquals(listOf<Outcome>(Outcome.Interrupted), log.outcomes)
    }

    @Test
    fun `FR-CON-05 FR-NET-07 reconnecting to the same app keeps the list`() {
        val log = log().receiveAll(request(1), response(1))
        log.sessionEnded()
        log.sessionStarted("device", "com.example.app")
        log.receive(request(1))
        assertEquals(2, log.snapshot().size)
    }

    @Test
    fun `FR-CON-06 FR-NET-07 connecting to another app or device clears the previous list`() {
        val log = log().receiveAll(request(1))
        log.sessionEnded()
        log.sessionStarted("device", "com.example.other")
        assertEquals(emptyList(), log.snapshot())

        log.receive(request(2))
        log.sessionEnded()
        log.sessionStarted("tablet", "com.example.other")
        assertEquals(emptyList(), log.snapshot())

        // The same package in another user space (dual app, work profile) is a different app.
        log.receive(request(3))
        log.sessionEnded()
        log.sessionStarted("tablet", "com.example.other", userId = 95)
        assertEquals(emptyList(), log.snapshot())
    }

    @Test
    fun `NFR-PERF-08 NFR-REL-04 the list keeps at most 10000 rows dropping the oldest first`() {
        val log = log()
        for (id in 1L..10_002L) log.receive(request(id))
        assertEquals(10_000, log.snapshot().size)
        assertEquals(3L, log.ids.first())
        assertEquals(10_002L, log.ids.last())

        // A late response to a dropped request has no effect.
        log.receive(response(1))
        assertEquals(10_000, log.snapshot().size)
        assertTrue(log.outcomes.all { it == Outcome.Pending })
    }

    @Test
    fun `NFR-REL-04 over the body total cap only bodies of the oldest rows are dropped while rows and headers stay`() {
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
    fun `NFR-REL-04 late response bodies count toward the total and bodies of dropped rows are subtracted`() {
        val log = log(maxEntries = 2, maxBodyBytes = 8)
        log.receiveAll(request(1, body = body("aaaa")), request(2), request(3, body = body("cccc")))
        // Row 1 was dropped by the row cap, so only 4 bytes of body remain and 4 more bytes fit.
        log.receive(response(3, body = body("dddd")))
        val last = log.snapshot().last()
        assertFalse(last.requestBody!!.discarded)
        assertFalse(assertIs<Outcome.Completed>(last.outcome).body!!.discarded)

        log.receive(response(2, body = body("e")))
        assertTrue(assertIs<Outcome.Completed>(log.outcomes.first()).body!!.discarded)
        assertFalse(log.snapshot().last().requestBody!!.discarded)
    }

    @Test
    fun `FR-NET-12 clearing empties the list and drops responses to requests made before clearing`() {
        val log = log(maxBodyBytes = 8).receiveAll(request(1, body = body("aaaaaaaa")))
        log.clear()
        assertEquals(emptyList(), log.snapshot())

        log.receive(response(1))
        assertEquals(emptyList(), log.snapshot())

        // Clearing also resets the body total.
        log.receive(request(2, body = body("bbbbbbbb")))
        assertFalse(log.snapshot().single().requestBody!!.discarded)
        assertNull(log.snapshot().single().outcome.takeIf { it != Outcome.Pending })
    }
}
