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
    fun `FR-NET-10 distinguishes no body, empty body and discarded body`() {
        assertEquals<BodyContent>(BodyContent.None, bodyContent(null, emptyList()))
        assertEquals<BodyContent>(BodyContent.Empty, content("", "application/json"))
        val discarded = CapturedBody.of(HttpBody(byteArrayOf(1), 1, false)).discard()
        assertEquals<BodyContent>(BodyContent.Discarded, bodyContent(discarded, emptyList()))
    }

    @Test
    fun `FR-NET-04 a body that arrives truncated with no content is distinguished from an empty body`() {
        val body = CapturedBody.of(HttpBody(ByteArray(0), 5_000, truncated = true))
        assertEquals<BodyContent>(BodyContent.NotCaptured, bodyContent(body, headers("application/json")))
    }

    @Test
    fun `FR-NET-11 JSON bodies are shown formatted`() {
        val expected = json("{\n  \"a\": 1\n}")
        assertEquals<BodyContent>(expected, content("{\"a\":1}", "application/json; charset=utf-8"))
        assertEquals<BodyContent>(expected, content("{\"a\":1}", "application/problem+json"))
        // Formatted if the content is JSON, even if undeclared or declared wrongly.
        assertEquals<BodyContent>(expected, content("{\"a\":1}", null))
        assertEquals<BodyContent>(expected, content("\uFEFF{\"a\":1}", "text/plain"))
    }

    @Test
    fun `FR-NET-11 NFR-REL-05 invalid JSON shows the original text and is marked as an error only when declared as JSON`() {
        assertEquals<BodyContent>(BodyContent.Text("{oops", TextKind.InvalidJson), content("{oops", "application/json"))
        assertEquals<BodyContent>(BodyContent.Text("{\"a\":", TextKind.InvalidJson), content("{\"a\":", "application/json"))
        assertEquals<BodyContent>(BodyContent.Text("[INFO] started", TextKind.Plain), content("[INFO] started", "text/plain"))
        val deep = "[".repeat(200)
        assertEquals<BodyContent>(BodyContent.Text(deep, TextKind.UnformattedJson), content(deep, "application/json"))
    }

    @Test
    fun `FR-NET-04 FR-NET-11 truncated JSON is formatted up to what was received and a cut-off last character is not an error`() {
        val data = "{\"name\":\"가".encodeToByteArray()
        val cut = data.copyOf(data.size - 1)
        assertEquals<BodyContent>(json("{\n  \"name\": \""), content(cut, "application/json", truncated = true))
        // A cut-off character in a body that was not truncated is broken.
        assertEquals<BodyContent>(BodyContent.Binary("text/plain"), content(cut, "text/plain"))
    }

    @Test
    fun `FR-NET-10 text bodies are read with the Content-Type charset`() {
        val korean = "안녕"
        assertEquals<BodyContent>(BodyContent.Text(korean, TextKind.Plain), content(korean, "text/plain"))
        val latin1 = "café".toByteArray(Charsets.ISO_8859_1)
        assertEquals<BodyContent>(BodyContent.Text("café", TextKind.Plain), content(latin1, "text/html; charset=\"ISO-8859-1\""))
        assertEquals<BodyContent>(BodyContent.Text("a=1", TextKind.Plain), content("a=1", "text/plain; charset=unknown-charset"))
        assertEquals<BodyContent>(BodyContent.Text("<svg/>", TextKind.Plain), content("<svg/>", "image/svg+xml"))
    }

    @Test
    fun `FR-NET-10 non-text bodies report their kind instead of content`() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00)
        assertEquals<BodyContent>(BodyContent.Binary("image/png"), content(png, "image/png"))
        assertEquals<BodyContent>(BodyContent.Binary("application/octet-stream"), content("abc", "application/octet-stream"))
        assertEquals<BodyContent>(BodyContent.Binary(null), content(png, null))
        assertEquals<BodyContent>(BodyContent.Binary(null), content(byteArrayOf(1, 2, 3, 4), null))
    }

    @Test
    fun `FR-NET-10 NFR-REL-05 a body declared as text but still compressed is not shown as garbled text`() {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write("{\"a\":1}".repeat(100).encodeToByteArray()) }
        assertEquals<BodyContent>(BodyContent.Binary("application/json"), content(out.toByteArray(), "application/json"))
        assertEquals<BodyContent>(
            BodyContent.Binary("text/plain"),
            content(out.toByteArray(), "text/plain; charset=iso-8859-1"),
        )
    }

    @Test
    fun `NFR-SEC-03 FR-NET-06 a masked Content-Type is treated as unknown kind`() {
        assertNull(mimeType(listOf(HttpHeader("Content-Type", "<masked>", masked = true))))
        assertEquals("text/html", mimeType(listOf(HttpHeader("CONTENT-TYPE", "Text/HTML; charset=utf-8"))))
        assertNull(mimeType(listOf(HttpHeader("Content-Type", "garbage"))))
    }

    @Test
    fun `FR-NET-13 the text to copy is the body as received, not the formatted one`() {
        val raw = "{\"b\":2,  \"a\":1.50}"
        val body = CapturedBody.of(HttpBody(raw.encodeToByteArray(), raw.length.toLong(), false))
        assertEquals(raw, originalText(body, headers("application/json")))
        // Read with the declared charset, like what is shown.
        val latin1 = CapturedBody.of(HttpBody(byteArrayOf(0x63, 0x61, 0x66, 0xE9.toByte()), 4, false))
        assertEquals("café", originalText(latin1, headers("text/plain; charset=ISO-8859-1")))
        // A truncated body ending in the middle of a character gives the whole characters received.
        val cut = "{\"k\":\"한".encodeToByteArray().let { it.copyOf(it.size - 1) }
        assertEquals("{\"k\":\"", originalText(CapturedBody.of(HttpBody(cut, 100, true)), headers("application/json")))
    }

    @Test
    fun `FR-NET-13 bodies without text content have nothing to copy`() {
        val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
        assertNull(originalText(null, emptyList()))
        assertNull(originalText(CapturedBody.of(HttpBody(ByteArray(0), 0, false)), headers("text/plain")))
        assertNull(originalText(CapturedBody.of(HttpBody(ByteArray(0), 5_000, true)), headers("application/json")))
        assertNull(originalText(CapturedBody.of(HttpBody(png, 4, false)), headers("image/png")))
        assertNull(originalText(CapturedBody.of(HttpBody(byteArrayOf(0, 1, 2, -1), 4, false)), headers("text/plain")))
        assertNull(originalText(CapturedBody.of(HttpBody("abc".encodeToByteArray(), 3, false)).discard(), emptyList()))
    }

    @Test
    fun `NFR-PERF-08 large bodies are drawn split by lines and a length cap`() {
        assertEquals(listOf("ab", "cd", "e", "", "f"), displayLines("abcde\r\n\nf", maxLength = 2))
        // Surrogate pairs are not split.
        assertEquals(listOf("a", "😀"), displayLines("a😀", maxLength = 2))
    }
}
