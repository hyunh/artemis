package hyunh.artemis.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class PreferencesTextTest {
    @Test
    fun `FR-STO-04 a string is cut at a UTF-8 boundary and never splits a character or a surrogate pair`() {
        val emoji = "😀" // 4 bytes in UTF-8, two chars
        assertEquals("a" to 9L, "a$emoji$emoji".cutUtf8(4))
        assertEquals("a$emoji" to 9L, "a$emoji$emoji".cutUtf8(5))
        assertEquals("가" to 6L, "가나".cutUtf8(5))
        assertEquals("abc" to null, "abc".cutUtf8(3))
        assertNull("".cutUtf8(0).second)
    }

    @Test
    fun `FR-STO-04 the UTF-8 size counts each character's bytes`() {
        assertEquals(0, "".utf8Size())
        assertEquals(1 + 2 + 3 + 4, "aé가😀".utf8Size())
        // An unpaired surrogate is sent as a replacement character.
        assertEquals(3, "\uD800".utf8Size())
    }
}
