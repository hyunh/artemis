package hyunh.artemis.host.ui

import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.DatabaseProblem
import hyunh.artemis.core.SqlValue
import hyunh.artemis.core.SqliteEngine
import hyunh.artemis.core.TableColumn
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class DatabaseTextTest {
    private val english = EnglishStrings
    private val korean = KoreanStrings

    @Test
    fun `FR-STO-12 NULL, empty text and the text NULL look different in a cell`() {
        val nullCell = cellText(english, SqlValue.Null)
        val empty = cellText(english, SqlValue.Text(""))
        val word = cellText(english, SqlValue.Text("NULL"))
        assertEquals(TableCell("NULL", muted = true), nullCell)
        assertEquals(TableCell("empty text", muted = true), empty)
        assertEquals(TableCell("NULL", muted = false), word)
        assertNotEquals(nullCell, word)
    }

    @Test
    fun `FR-STO-12 integers and reals stay apart, and a BLOB shows its first bytes in hex and its size`() {
        assertEquals("1", cellText(english, SqlValue.Integer(1)).text)
        assertEquals("1.0", cellText(english, SqlValue.Real(1.0)).text)
        assertEquals("x'00ff10' · 3 B", cellText(english, SqlValue.Blob(byteArrayOf(0, -1, 16))).text)
        assertEquals("x'0001020304050607…' · 200.0 KB", cellText(english, SqlValue.Blob(ByteArray(256) { it.toByte() }, 204_800)).text)
    }

    @Test
    fun `FR-STO-12 the details say how each value was stored, beside the declared type`() {
        val column = TableColumn("id", "INTEGER", notNull = true, primaryKey = 1)
        assertEquals("INTEGER · NOT NULL · PK · text · 2 characters", valueSummary(english, column, SqlValue.Text("42")))
        assertEquals("INTEGER · NOT NULL · PK · integer", valueSummary(english, column, SqlValue.Integer(42)))
        assertEquals("INTEGER · NOT NULL · PK · 정수", valueSummary(korean, column, SqlValue.Integer(42)))
        assertEquals("NULL", valueSummary(english, TableColumn("x", "", false, 0), SqlValue.Null))
    }

    @Test
    fun `FR-STO-11 columns show their declared type, NOT NULL and primary key position`() {
        assertEquals("TEXT", columnSubtitle(TableColumn("name", "TEXT", false, 0)))
        assertEquals("INTEGER · NOT NULL · PK 2", columnSubtitle(TableColumn("b", "INTEGER", true, 2)))
        assertEquals("", columnSubtitle(TableColumn("c", "", false, 0)))
    }

    @Test
    fun `FR-STO-11 the range shown and the total rows are given in both languages`() {
        val page = DatabaseMessage.Page(1, "a.db", "t", SqliteEngine.Framework, emptyList(), 100, 1_000_000, List(100) { emptyList() })
        assertEquals("Rows 101–200 of 1,000,000", pageRangeText(english, page))
        assertEquals("전체 1,000,000행 중 101–200행", pageRangeText(korean, page))
        assertEquals("0 rows", pageRangeText(english, page.copy(offset = 0, totalRows = 0, rows = emptyList())))
    }

    @Test
    fun `FR-STO-04 a cut value says so with its original size`() {
        val text = SqlValue.Text("한".repeat(4096), length = 10_000)
        assertTrue(cellText(english, text).text.endsWith("…"))
        assertTrue(fullValue(english, text).text.endsWith("Truncated: the first 4,096 of 10,000 characters."))
        assertTrue(fullValue(korean, text).text.endsWith("잘림: 전체 10,000자 중 앞 4,096자만 받았습니다."))
        val blob = fullValue(english, SqlValue.Blob(ByteArray(256), length = 3_000_000)).text
        assertTrue(blob.startsWith("0000  00 00"), blob)
        assertTrue(blob.endsWith("Truncated: received the first 256 B of 2.9 MB."), blob)
    }

    @Test
    fun `FR-STO-03 every reason a database was not read has a text in both languages`() {
        for (strings in listOf<Strings>(english, korean)) {
            for (problem in DatabaseProblem.entries - DatabaseProblem.None) {
                assertTrue(strings.databaseProblem(problem, "libsqlcipher.so").isNotBlank(), "$problem")
            }
            assertTrue("libsqlcipher.so" in strings.databaseProblem(DatabaseProblem.OtherSqliteLibrary, "libsqlcipher.so"))
            for (engine in SqliteEngine.entries) assertTrue(strings.engine(engine).isNotBlank())
        }
    }
}
