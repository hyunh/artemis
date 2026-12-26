package hyunh.artemis.host.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import kotlin.test.Test
import kotlin.test.assertEquals

class HighlightTest {
    private val colors = JsonColors(key = Color.Blue, string = Color.Green, number = Color.Red, literal = Color.Magenta)

    /** The colored parts of a text, in order, with parts of the same color sharing a number. */
    private fun AnnotatedString.parts(): List<Pair<String, Int>> {
        val colors = spanStyles.map { it.item.color }.distinct()
        return spanStyles.sortedBy { it.start }.map { text.substring(it.start, it.end) to colors.indexOf(it.item.color) }
    }

    @Test
    fun `JSON keys, strings, numbers and literals get their own colors and the text stays as it is`() {
        val line = """  "id": -1.5e3, "name": "a \"b\": 7", "ok": true, "none": null"""
        val highlighted = highlightJson(line, colors)
        assertEquals(line, highlighted.text)
        assertEquals(
            listOf(
                "\"id\"" to 0, "-1.5e3" to 1, "\"name\"" to 0, """"a \"b\": 7"""" to 2,
                "\"ok\"" to 0, "true" to 3, "\"none\"" to 0, "null" to 3,
            ),
            highlighted.parts(),
        )
    }

    @Test
    fun `a line cut in the middle of a string does not break highlighting`() {
        for (line in listOf("", "\"", "\"abc", "abc\\\",", "\\", "\"" + "x".repeat(2_000))) {
            assertEquals(line, highlightJson(line, colors).text)
        }
    }

    @Test
    fun `the host of a URL is dimmed and its path is not`() {
        fun dimmed(url: String) = urlText(url, Color.Gray).let { text ->
            assertEquals(url, text.text)
            text.parts().map { it.first }
        }
        assertEquals(listOf("https://api.example.com"), dimmed("https://api.example.com/v1/users?next=https://b.c/"))
        assertEquals(emptyList(), dimmed("https://api.example.com"))
        assertEquals(emptyList(), dimmed("not a url"))
        // Without a path, the host ends at the query or fragment even when it holds a '/'.
        assertEquals(listOf("https://api.example.com"), dimmed("https://api.example.com?next=https://b.c/"))
        assertEquals(listOf("https://api.example.com"), dimmed("https://api.example.com#/home"))
    }

    @Test
    fun `without the host, a URL with no path shows its query rather than part of it`() {
        val url = "https://api.example.com?next=https://b.c/"
        assertEquals("?next=https://b.c/", url.substring(pathStart(url)))
        assertEquals("/v1/users?next=https://b.c/", "https://api.example.com/v1/users?next=https://b.c/".let { it.substring(pathStart(it)) })
        assertEquals("https://api.example.com", "https://api.example.com".let { it.substring(pathStart(it)) })
    }
}
