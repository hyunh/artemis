package hyunh.artemis.host.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

class NetworkFilterTest {
    private val entries = NetworkLog().run {
        sessionStarted("device", "com.example.app")
        listOf(
            request(1, url = "https://api.example.com/Users"),
            response(1, statusCode = 200),
            request(2, method = "post", url = "https://api.example.com/login"),
            response(2, statusCode = 302),
            request(3, method = "DELETE", url = "https://cdn.example.com/users/1"),
            response(3, statusCode = 404),
            request(4, method = "POST"),
            response(4, statusCode = 503),
            request(5),
            failure(5),
            request(6),
        ).forEach(::receive)
        sessionEnded()
        sessionStarted("device", "com.example.app")
        receive(request(7))
        snapshot()
    }

    private fun ids(filter: NetworkFilter) = filter.apply(entries).map { it.requestId.toInt() }

    @Test
    fun `FR-NET-09 an empty filter shows everything`() {
        assertSame(entries, NetworkFilter().apply(entries))
        assertSame(entries, NetworkFilter(url = "  ").apply(entries))
    }

    @Test
    fun `FR-NET-09 URL search is a case-insensitive substring match`() {
        assertEquals(listOf(1, 3), ids(NetworkFilter(url = "users")))
        assertEquals(listOf(3), ids(NetworkFilter(url = " CDN.example ")))
        assertEquals(emptyList(), ids(NetworkFilter(url = "nothing")))
    }

    @Test
    fun `FR-NET-09 several methods can be selected to filter`() {
        assertEquals(listOf(2, 4), ids(NetworkFilter(methods = setOf("POST"))))
        assertEquals(listOf(2, 3, 4), ids(NetworkFilter(methods = setOf("POST", "DELETE"))))
    }

    @Test
    fun `FR-NET-09 filters by status group and counts interrupted as failed`() {
        assertEquals(listOf(1), ids(NetworkFilter(statuses = setOf(StatusGroup.Success))))
        assertEquals(listOf(2), ids(NetworkFilter(statuses = setOf(StatusGroup.Redirect))))
        assertEquals(listOf(3, 4), ids(NetworkFilter(statuses = setOf(StatusGroup.ClientError, StatusGroup.ServerError))))
        assertEquals(listOf(5, 6), ids(NetworkFilter(statuses = setOf(StatusGroup.Failed))))
        assertEquals(listOf(7), ids(NetworkFilter(statuses = setOf(StatusGroup.Pending))))
    }

    @Test
    fun `FR-NET-09 status code matches exactly and is ORed with status groups`() {
        assertEquals(listOf(3), ids(NetworkFilter(statusCode = "404")))
        assertEquals(emptyList(), ids(NetworkFilter(statusCode = "40")))
        assertEquals(listOf(1, 3), ids(NetworkFilter(statusCode = "404", statuses = setOf(StatusGroup.Success))))
    }

    @Test
    fun `FR-NET-09 different fields must all match`() {
        val filter = NetworkFilter(url = "example.com", methods = setOf("POST"), statuses = setOf(StatusGroup.ServerError))
        assertEquals(listOf(4), ids(filter))
    }

    @Test
    fun `FR-NET-09 method choices are those in the list plus those selected`() {
        assertEquals(listOf("DELETE", "GET", "POST"), methodOptions(entries, emptySet()))
        assertEquals(listOf("PUT"), methodOptions(emptyList(), setOf("PUT")))
    }
}
