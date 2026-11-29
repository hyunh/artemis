package hyunh.artemis.host.network

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class JsonFormatterTest {
    private fun formatted(input: String) = assertIs<JsonFormat.Formatted>(formatJson(input), input).text

    @Test
    fun `FR-NET-11 객체와 배열을 들여 써 정렬한다`() {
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
        assertEquals(expected, formatted(expected), "이미 정렬한 것은 그대로다")
    }

    @Test
    fun `FR-NET-11 숫자 표기와 키 순서와 중복 키와 문자열 안의 글자는 바꾸지 않는다`() {
        val result = formatted("""{"z":12345678901234567890.50e+2,"a":"{,:} \" \u00e9","z":-0}""")
        assertEquals(
            listOf("{", """  "z": 12345678901234567890.50e+2,""", """  "a": "{,:} \" \u00e9",""", """  "z": -0""", "}"),
            result.lines(),
        )
    }

    @Test
    fun `FR-NET-11 값 하나짜리 JSON도 받는다`() {
        assertEquals("123", formatted(" 123 \n"))
        assertEquals("\"text\"", formatted("\"text\""))
    }

    @Test
    fun `NFR-REL-05 문법에 맞지 않는 JSON은 정렬하지 않는다`() {
        listOf(
            "{a:1}", "{\"a\" 1}", "{\"a\":1,}", "[1,]", "[1 2]", "[}", "{]", "{} {}", "01", "1.e3 ", "NaN ",
            "<html>", "\"\\x\"", "\"\\u12zz\"", "\"line\nbreak\"", ",", ":", "]",
        ).forEach { assertEquals<JsonFormat>(JsonFormat.Invalid, formatJson(it), it) }
    }

    @Test
    fun `FR-NET-04 FR-NET-11 중간에 끝난 JSON은 거기까지 정렬한다`() {
        val result = assertIs<JsonFormat.Incomplete>(formatJson("""{"items":[{"name":"abc"""))
        assertEquals(listOf("{", """  "items": [""", "    {", """      "name": "abc"""), result.text.lines())

        listOf("", "{", "[1,", "{\"a\":", "tru", "-", "12.", "\"\\", "\"\\u12").forEach {
            assertIs<JsonFormat.Incomplete>(formatJson(it), it)
        }
    }

    @Test
    fun `NFR-REL-05 지나치게 깊거나 커지는 JSON은 정렬을 포기하고 죽지 않는다`() {
        assertEquals<JsonFormat>(JsonFormat.TooComplex, formatJson("[".repeat(1_000_000)))
        val wide = "[".repeat(100) + "1,".repeat(100_000) + "1" + "]".repeat(100)
        assertEquals<JsonFormat>(JsonFormat.TooComplex, formatJson(wide))
        assertIs<JsonFormat.Formatted>(formatJson("[".repeat(100) + "]".repeat(100)))
    }
}
