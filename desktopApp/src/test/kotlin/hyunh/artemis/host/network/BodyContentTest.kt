package hyunh.artemis.host.network

import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.HttpHeader
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class BodyContentTest {
    private fun headers(contentType: String?) = listOfNotNull(contentType?.let { HttpHeader("content-type", it) })

    private fun content(data: ByteArray, contentType: String?, truncated: Boolean = false) =
        bodyContent(CapturedBody.of(HttpBody(data, data.size.toLong(), truncated)), headers(contentType))

    private fun content(text: String, contentType: String?, truncated: Boolean = false) =
        content(text.encodeToByteArray(), contentType, truncated)

    private fun json(text: String) = BodyContent.Text(text, TextKind.Json)

    @Test
    fun `FR-NET-10 바디 없음과 빈 바디와 버린 바디를 구분한다`() {
        assertEquals<BodyContent>(BodyContent.None, bodyContent(null, emptyList()))
        assertEquals<BodyContent>(BodyContent.Empty, content("", "application/json"))
        val discarded = CapturedBody.of(HttpBody(byteArrayOf(1), 1, false)).discard()
        assertEquals<BodyContent>(BodyContent.Discarded, bodyContent(discarded, emptyList()))
    }

    @Test
    fun `FR-NET-04 내용 없이 잘렸다고 온 바디는 빈 바디와 구분한다`() {
        val body = CapturedBody.of(HttpBody(ByteArray(0), 5_000, truncated = true))
        assertEquals<BodyContent>(BodyContent.NotCaptured, bodyContent(body, headers("application/json")))
    }

    @Test
    fun `FR-NET-11 JSON 바디는 정렬해 보여준다`() {
        val expected = json("{\n  \"a\": 1\n}")
        assertEquals<BodyContent>(expected, content("{\"a\":1}", "application/json; charset=utf-8"))
        assertEquals<BodyContent>(expected, content("{\"a\":1}", "application/problem+json"))
        // 알리지 않았거나 잘못 알렸어도 내용이 JSON이면 정렬한다.
        assertEquals<BodyContent>(expected, content("{\"a\":1}", null))
        assertEquals<BodyContent>(expected, content("\uFEFF{\"a\":1}", "text/plain"))
    }

    @Test
    fun `FR-NET-11 NFR-REL-05 잘못된 JSON은 원문을 보여주고 JSON이라 알린 때만 오류로 표시한다`() {
        assertEquals<BodyContent>(BodyContent.Text("{oops", TextKind.InvalidJson), content("{oops", "application/json"))
        assertEquals<BodyContent>(BodyContent.Text("{\"a\":", TextKind.InvalidJson), content("{\"a\":", "application/json"))
        assertEquals<BodyContent>(BodyContent.Text("[INFO] started", TextKind.Plain), content("[INFO] started", "text/plain"))
        val deep = "[".repeat(200)
        assertEquals<BodyContent>(BodyContent.Text(deep, TextKind.UnformattedJson), content(deep, "application/json"))
    }

    @Test
    fun `FR-NET-04 FR-NET-11 잘린 JSON은 받은 부분까지 정렬하며 끊긴 마지막 글자는 오류가 아니다`() {
        val data = "{\"name\":\"가".encodeToByteArray()
        val cut = data.copyOf(data.size - 1)
        assertEquals<BodyContent>(json("{\n  \"name\": \""), content(cut, "application/json", truncated = true))
        // 잘리지 않은 바디의 끊긴 글자는 깨진 것이다.
        assertEquals<BodyContent>(BodyContent.Binary("text/plain"), content(cut, "text/plain"))
    }

    @Test
    fun `FR-NET-10 텍스트 바디는 Content-Type의 문자 집합으로 읽는다`() {
        val korean = "안녕"
        assertEquals<BodyContent>(BodyContent.Text(korean, TextKind.Plain), content(korean, "text/plain"))
        val latin1 = "café".toByteArray(Charsets.ISO_8859_1)
        assertEquals<BodyContent>(BodyContent.Text("café", TextKind.Plain), content(latin1, "text/html; charset=\"ISO-8859-1\""))
        assertEquals<BodyContent>(BodyContent.Text("a=1", TextKind.Plain), content("a=1", "text/plain; charset=unknown-charset"))
        assertEquals<BodyContent>(BodyContent.Text("<svg/>", TextKind.Plain), content("<svg/>", "image/svg+xml"))
    }

    @Test
    fun `FR-NET-10 텍스트가 아닌 바디는 내용 대신 종류를 알린다`() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00)
        assertEquals<BodyContent>(BodyContent.Binary("image/png"), content(png, "image/png"))
        assertEquals<BodyContent>(BodyContent.Binary("application/octet-stream"), content("abc", "application/octet-stream"))
        assertEquals<BodyContent>(BodyContent.Binary(null), content(png, null))
        assertEquals<BodyContent>(BodyContent.Binary(null), content(byteArrayOf(1, 2, 3, 4), null))
    }

    @Test
    fun `FR-NET-10 NFR-REL-05 텍스트라고 알렸어도 압축된 채로 온 바디는 깨진 글자로 보이지 않는다`() {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write("{\"a\":1}".repeat(100).encodeToByteArray()) }
        assertEquals<BodyContent>(BodyContent.Binary("application/json"), content(out.toByteArray(), "application/json"))
        assertEquals<BodyContent>(
            BodyContent.Binary("text/plain"),
            content(out.toByteArray(), "text/plain; charset=iso-8859-1"),
        )
    }

    @Test
    fun `NFR-SEC-03 FR-NET-06 가려진 Content-Type은 종류를 알 수 없는 것으로 본다`() {
        assertNull(mimeType(listOf(HttpHeader("Content-Type", "<masked>", masked = true))))
        assertEquals("text/html", mimeType(listOf(HttpHeader("CONTENT-TYPE", "Text/HTML; charset=utf-8"))))
        assertNull(mimeType(listOf(HttpHeader("Content-Type", "garbage"))))
    }

    @Test
    fun `NFR-PERF-08 큰 바디는 줄과 길이 상한으로 나눠 그린다`() {
        assertEquals(listOf("ab", "cd", "e", "", "f"), displayLines("abcde\r\n\nf", maxLength = 2))
        // 보조 문자는 갈라놓지 않는다.
        assertEquals(listOf("a", "😀"), displayLines("a😀", maxLength = 2))
    }
}
