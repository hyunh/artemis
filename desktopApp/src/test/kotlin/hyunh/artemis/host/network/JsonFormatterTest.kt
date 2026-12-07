package hyunh.artemis.host.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class JsonFormatterTest {
    private fun formatted(input: String) = assertIs<JsonFormat.Formatted>(formatJson(input), input).text

    @Test
    fun `FR-NET-11 indents objects and arrays`() {
        val expected = """
            {
              "id": 1,
              "tags": [
                "a",
                true,
                null
              ],
              "empty": {},
              "none": []
            }
        """.trimIndent()
        assertEquals(expected, formatted("""{"id":1,"tags":["a",true,null],"empty":{ },"none":[ ]}"""))
        assertEquals(expected, formatted(expected), "already formatted input is unchanged")
    }

    @Test
    fun `FR-NET-11 does not change number notation, key order, duplicate keys or characters inside strings`() {
        val result = formatted("""{"z":12345678901234567890.50e+2,"a":"{,:} \" \u00e9","z":-0}""")
        assertEquals(
            listOf("{", """  "z": 12345678901234567890.50e+2,""", """  "a": "{,:} \" \u00e9",""", """  "z": -0""", "}"),
            result.lines(),
        )
    }

    @Test
    fun `FR-NET-11 accepts a single-value JSON`() {
        assertEquals("123", formatted(" 123 \n"))
        assertEquals("\"text\"", formatted("\"text\""))
    }

    @Test
    fun `NFR-REL-05 does not format invalid JSON`() {
        listOf(
            "{a:1}", "{\"a\" 1}", "{\"a\":1,}", "[1,]", "[1 2]", "[}", "{]", "{} {}", "01", "1.e3 ", "NaN ",
            "<html>", "\"\\x\"", "\"\\u12zz\"", "\"line\nbreak\"", ",", ":", "]",
        ).forEach { assertEquals<JsonFormat>(JsonFormat.Invalid, formatJson(it), it) }
    }

    @Test
    fun `FR-NET-04 FR-NET-11 JSON that ends midway is formatted up to that point`() {
        val result = assertIs<JsonFormat.Incomplete>(formatJson("""{"items":[{"name":"abc"""))
        assertEquals(listOf("{", """  "items": [""", "    {", """      "name": "abc"""), result.text.lines())

        listOf("", "{", "[1,", "{\"a\":", "tru", "-", "12.", "\"\\", "\"\\u12").forEach {
            assertIs<JsonFormat.Incomplete>(formatJson(it), it)
        }
    }

    @Test
    fun `NFR-REL-05 overly deep or large JSON gives up formatting without crashing`() {
        assertEquals<JsonFormat>(JsonFormat.TooComplex, formatJson("[".repeat(1_000_000)))
        val wide = "[".repeat(100) + "1,".repeat(100_000) + "1" + "]".repeat(100)
        assertEquals<JsonFormat>(JsonFormat.TooComplex, formatJson(wide))
        assertIs<JsonFormat.Formatted>(formatJson("[".repeat(100) + "]".repeat(100)))
    }
}
