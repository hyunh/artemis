package hyunh.artemis.sdk.internal.storage.database

import hyunh.artemis.core.DatabaseTable
import hyunh.artemis.core.SqlValue
import hyunh.artemis.core.TableColumn
import hyunh.artemis.core.TableKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class DatabaseQueriesTest {
    private val master = listOf(
        listOf("table", "ActiveUser", null),
        listOf("view", "ActiveUserView", "CREATE VIEW ActiveUserView AS SELECT * FROM User"),
        listOf("table", "Note", "CREATE VIRTUAL TABLE `Note` USING FTS4(`body`)"),
        listOf("table", "Note_content", "CREATE TABLE 'Note_content'(docid INTEGER PRIMARY KEY, 'c0body')"),
        listOf("table", "Note_segdir", "CREATE TABLE 'Note_segdir'(level INTEGER)"),
        listOf("table", "Note_archive", "CREATE TABLE Note_archive(id INTEGER)"),
        listOf("table", "android_metadata", "CREATE TABLE android_metadata (locale TEXT)"),
        listOf("table", "room_master_table", "CREATE TABLE room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)"),
        listOf("table", "sqlite_sequence", "CREATE TABLE sqlite_sequence(name,seq)"),
        listOf("table", "sqlite_stat1", "CREATE TABLE sqlite_stat1(tbl,idx,stat)"),
    )

    private val userColumns = listOf(
        listOf(0L, "id", "INTEGER", 1L, null, 1L),
        listOf(1L, "name", "TEXT", 0L, null, 0L),
        listOf(2L, "untyped", null, 0L, null, 0L),
    )

    private fun connection() = FakeSqlConnection { sql ->
        when {
            sql.startsWith("SELECT type, name, sql FROM sqlite_master") -> master
            sql.startsWith("PRAGMA table_info") -> userColumns
            sql.startsWith("SELECT count(*)") -> listOf(listOf(42L))
            else -> emptyList()
        }
    }

    @Test
    fun `FR-STO-10 tables and views are listed with their kind, row count and columns`() {
        val tables = DatabaseQueries.tables(connection()).associateBy { it.name }
        assertEquals(master.map { it[1] }, tables.keys.toList())
        assertEquals(TableKind.Table, tables.getValue("ActiveUser").kind)
        assertEquals(TableKind.View, tables.getValue("ActiveUserView").kind)
        assertEquals(TableKind.Virtual, tables.getValue("Note").kind)
        assertTrue(tables.values.all { it.rowCount == 42L })
        assertEquals(
            listOf(TableColumn("id", "INTEGER", true, 1), TableColumn("name", "TEXT", false, 0), TableColumn("untyped", "", false, 0)),
            tables.getValue("ActiveUser").columns,
        )
    }

    @Test
    fun `FR-STO-10 tables made by Room, SQLite, Android and full-text search are marked internal`() {
        val internal = DatabaseQueries.tables(connection()).filter { it.internal }.map { it.name }
        assertEquals(
            listOf("Note_content", "Note_segdir", "android_metadata", "room_master_table", "sqlite_sequence", "sqlite_stat1"),
            internal,
        )
    }

    @Test
    fun `NFR-PERF-10 counting rows stops once the list's time budget is spent`() {
        var now = 0L
        val connection = FakeSqlConnection { sql ->
            when {
                sql.startsWith("SELECT type") -> master.take(3)
                sql.startsWith("SELECT count(*)") -> listOf(listOf(1L)).also { now += 200 }
                else -> emptyList()
            }
        }
        val counts = DatabaseQueries.tables(connection, budgetNanos = 300, now = { now }).map { it.rowCount }
        assertEquals(listOf(1L, 1L, DatabaseTable.UNKNOWN_ROWS), counts)
    }

    @Test
    fun `FR-STO-10 a table that cannot be counted is still listed`() {
        val connection = FakeSqlConnection { sql ->
            when {
                sql.startsWith("SELECT type") -> master.take(3)
                sql.startsWith("SELECT count(*) FROM \"Note\"") -> throw IllegalStateException("no such module: fts4")
                sql.startsWith("SELECT count(*)") -> listOf(listOf(5L))
                else -> emptyList()
            }
        }
        assertEquals(listOf(5L, 5L, DatabaseTable.UNKNOWN_ROWS), DatabaseQueries.tables(connection).map { it.rowCount })
    }

    @Test
    fun `FR-STO-13 the page's rows and the row count are read in one statement`() {
        val connection = FakeSqlConnection { sql ->
            when {
                sql.startsWith("PRAGMA") -> userColumns
                sql.startsWith("SELECT (SELECT count(*) FROM \"User\")") -> listOf(
                    listOf(1000L, 1L, 7L, 3L, "Kim", null, null),
                    listOf(1000L, 1L, 8L, 0L, "", null, null),
                )
                else -> error("unexpected statement: $sql")
            }
        }
        val page = DatabaseQueries.page(connection, "User", offset = 500, limit = 2)
        assertEquals(1000L, page.totalRows)
        assertEquals(2, page.rows.size)
        // One statement for the columns, one for rows and count together; no separate count.
        assertEquals(2, connection.statements.size)
        assertTrue(connection.statements[1].endsWith("FROM \"User\" LIMIT 2 OFFSET 500"))
    }

    @Test
    fun `FR-STO-12 values keep their stored type, and NULL stays apart from empty text`() {
        val connection = FakeSqlConnection { sql ->
            when {
                sql.startsWith("PRAGMA") -> userColumns
                else -> listOf(
                    listOf(3L, 1L, 7L, 3L, 0.5, null, null),
                    listOf(3L, 1L, 8L, 0L, "", 3L, byteArrayOf(1, 2, 3)),
                )
            }
        }
        val rows = DatabaseQueries.page(connection, "User", 0, 100).rows
        assertEquals(listOf(SqlValue.Integer(7), SqlValue.Real(0.5), SqlValue.Null), rows[0])
        assertEquals(listOf(SqlValue.Integer(8), SqlValue.Text(""), SqlValue.Blob(byteArrayOf(1, 2, 3))), rows[1])
    }

    @Test
    fun `FR-STO-04 text and blobs are cut in SQL and keep their original length`() {
        val connection = FakeSqlConnection { sql ->
            when {
                sql.startsWith("PRAGMA") -> userColumns
                else -> listOf(listOf(1L, 1L, 1L, 10_000L, "a".repeat(4096), 3_000_000L, ByteArray(256)))
            }
        }
        val page = DatabaseQueries.page(connection, "User", 0, 100)
        val select = connection.statements[1]
        assertTrue("substr(\"name\", 1, 4096)" in select, select)
        assertTrue("WHEN 'blob' THEN substr(\"name\", 1, 256)" in select, select)
        val text = page.rows.single()[1] as SqlValue.Text
        val blob = page.rows.single()[2] as SqlValue.Blob
        assertEquals(10_000L to true, text.length to text.truncated)
        assertEquals(3_000_000L to true, blob.length to blob.truncated)
    }

    @Test
    fun `NFR-REL-06 a page never asks for more rows than the limit and ends early past the size limit`() {
        val big = "x".repeat(4096)
        val connection = FakeSqlConnection { sql ->
            when {
                sql.startsWith("PRAGMA") -> List(100) { listOf(it.toLong(), "c$it", "TEXT", 0L, null, 0L) }
                // 100 columns of 4,096 characters: about 1.2MB a row, so the 4MiB limit is reached after 3 rows.
                else -> List(100) { listOf(100L) + List(100) { listOf(4096L, big) }.flatten() }
            }
        }
        val page = DatabaseQueries.page(connection, "Wide", 0, 10_000)
        assertTrue(connection.statements[1].endsWith("LIMIT 100 OFFSET 0"), connection.statements[1])
        assertEquals(3, page.rows.size)
        assertTrue(page.shortened)
        assertEquals(100L, page.totalRows)
    }

    @Test
    fun `FR-STO-11 a page past the last row still reports the row count`() {
        val connection = FakeSqlConnection { sql ->
            when {
                sql.startsWith("PRAGMA") -> userColumns
                sql.startsWith("SELECT count(*)") -> listOf(listOf(12L))
                else -> emptyList()
            }
        }
        val page = DatabaseQueries.page(connection, "User", 100, 100)
        assertEquals(12L, page.totalRows)
        assertEquals(emptyList<List<SqlValue>>(), page.rows)
    }

    @Test
    fun `NFR-ISO-06 names with quotes cannot break out of the statement`() {
        assertEquals("\"a\"\"; DROP TABLE x; --\"", DatabaseQueries.quote("a\"; DROP TABLE x; --"))
        val connection = FakeSqlConnection { emptyList() }
        assertFailsWith<IllegalStateException> { DatabaseQueries.page(connection, "a\"b", 0, 1) }
        assertEquals(listOf("PRAGMA table_info(\"a\"\"b\")"), connection.statements)
    }
}
