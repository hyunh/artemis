package hyunh.artemis.sdk.internal.storage.database

import hyunh.artemis.core.DatabaseTable
import hyunh.artemis.core.SqlValue
import hyunh.artemis.core.TableColumn
import hyunh.artemis.core.TableKind

/** Size limits of what is read from a database, so a large database never makes a large reply. */
internal object DatabaseLimits {
    /** Characters of a text value sent; the rest is cut, and the original length is sent along. */
    const val TEXT_CHARS = 4096

    /** Bytes of a blob value sent. */
    const val BLOB_BYTES = 256

    /** Rows in one page at most, whatever the Host asks for. */
    const val PAGE_ROWS = 100

    /** Bytes of values in one page at most. Past it, the page ends early and says it was shortened. */
    const val PAGE_BYTES = 4L * 1024 * 1024

    /** Time the list may spend counting rows. Tables not counted by then are counted when their page is read. */
    const val COUNT_BUDGET_NANOS = 300_000_000L
}

/** The rows of a page and the table's row count, read in one statement. */
internal class PageRows(val columns: List<TableColumn>, val totalRows: Long, val rows: List<List<SqlValue>>, val shortened: Boolean)

/** Reads tables and rows through a [SqlConnection]. Only reads; never writes or changes settings stored in the file. */
internal object DatabaseQueries {
    /**
     * The tables and views of the database, with their columns and row counts. Counting stops once [budgetNanos] is
     * spent; the rest get [DatabaseTable.UNKNOWN_ROWS].
     */
    fun tables(
        connection: SqlConnection,
        budgetNanos: Long = DatabaseLimits.COUNT_BUDGET_NANOS,
        now: () -> Long = System::nanoTime,
    ): List<DatabaseTable> {
        class Entry(val name: String, val kind: TableKind)
        val entries = mutableListOf<Entry>()
        connection.query("SELECT type, name, sql FROM sqlite_master WHERE type IN ('table', 'view') ORDER BY name") { row ->
            val sql = if (row.type(2) == SqlType.Text) row.text(2) else ""
            val kind = when {
                row.text(0) == "view" -> TableKind.View
                VIRTUAL_TABLE.containsMatchIn(sql) -> TableKind.Virtual
                else -> TableKind.Table
            }
            entries += Entry(row.text(1), kind)
            true
        }
        val virtualTables = entries.filter { it.kind == TableKind.Virtual }.map { it.name }
        val deadline = now() + budgetNanos
        return entries.map { entry ->
            DatabaseTable(
                name = entry.name,
                kind = entry.kind,
                internal = isInternal(entry.name, virtualTables),
                // A virtual table whose module this SQLite lacks cannot be read; it is still listed.
                rowCount = if (now() < deadline) runCatching { count(connection, entry.name) }.getOrDefault(DatabaseTable.UNKNOWN_ROWS) else DatabaseTable.UNKNOWN_ROWS,
                columns = runCatching { columns(connection, entry.name) }.getOrDefault(emptyList()),
            )
        }
    }

    /**
     * Up to [limit] rows of [table] from row [offset], with the row count read in the same statement, so both show the
     * same moment even while the app writes. Text and blobs are cut to [DatabaseLimits].
     */
    fun page(connection: SqlConnection, table: String, offset: Long, limit: Int): PageRows {
        val columns = columns(connection, table)
        if (columns.isEmpty()) throw IllegalStateException("$table has no columns that can be read")
        val rowLimit = limit.coerceIn(1, DatabaseLimits.PAGE_ROWS)
        val select = buildString {
            append("SELECT (SELECT count(*) FROM ").append(quote(table)).append(')')
            columns.forEach { column ->
                val name = quote(column.name)
                append(", length(").append(name).append("), CASE typeof(").append(name).append(')')
                append(" WHEN 'text' THEN substr(").append(name).append(", 1, ").append(DatabaseLimits.TEXT_CHARS).append(')')
                append(" WHEN 'blob' THEN substr(").append(name).append(", 1, ").append(DatabaseLimits.BLOB_BYTES).append(')')
                append(" ELSE ").append(name).append(" END")
            }
            append(" FROM ").append(quote(table))
            append(" LIMIT ").append(rowLimit).append(" OFFSET ").append(offset.coerceAtLeast(0))
        }
        var total: Long? = null
        var bytes = 0L
        var shortened = false
        val rows = mutableListOf<List<SqlValue>>()
        connection.query(select) { row ->
            total = row.long(0)
            val values = columns.indices.map { index -> value(row, lengthColumn = 1 + index * 2) }
            bytes += values.sumOf { it.sizeBytes }
            if (rows.isNotEmpty() && bytes > DatabaseLimits.PAGE_BYTES) {
                shortened = true
                false
            } else {
                rows += values
                true
            }
        }
        // No rows means the count was never read with them; then it stands alone.
        return PageRows(columns, total ?: count(connection, table), rows, shortened)
    }

    /** Columns as declared, from `PRAGMA table_info` (also works for views). */
    fun columns(connection: SqlConnection, table: String): List<TableColumn> {
        val columns = mutableListOf<TableColumn>()
        connection.query("PRAGMA table_info(${quote(table)})") { row ->
            // cid, name, type, notnull, dflt_value, pk
            columns += TableColumn(
                name = row.text(1),
                declaredType = if (row.type(2) == SqlType.Text) row.text(2) else "",
                notNull = row.long(3) != 0L,
                primaryKey = row.long(5).toInt(),
            )
            true
        }
        return columns
    }

    private fun count(connection: SqlConnection, table: String): Long {
        var count = DatabaseTable.UNKNOWN_ROWS
        connection.query("SELECT count(*) FROM ${quote(table)}") { row ->
            count = row.long(0)
            false
        }
        return count
    }

    /** The value at `lengthColumn + 1`, with its original length from `lengthColumn`. */
    private fun value(row: SqlRow, lengthColumn: Int): SqlValue {
        val column = lengthColumn + 1
        return when (row.type(column)) {
            SqlType.Null -> SqlValue.Null
            SqlType.Integer -> SqlValue.Integer(row.long(column))
            SqlType.Real -> SqlValue.Real(row.double(column))
            SqlType.Text -> SqlValue.Text(row.text(column), row.long(lengthColumn))
            SqlType.Blob -> SqlValue.Blob(row.blob(column), row.long(lengthColumn))
        }
    }

    /**
     * Whether a table was made by Room, SQLite or Android rather than by the app, or is a shadow table that a virtual
     * table (full-text search, R-tree) keeps its data in.
     */
    fun isInternal(name: String, virtualTables: List<String>): Boolean =
        name in INTERNAL_TABLES ||
            name.startsWith("sqlite_") ||
            virtualTables.any { virtual -> name.startsWith("${virtual}_") && name.removePrefix("${virtual}_") in SHADOW_SUFFIXES }

    /** [name] as an SQL identifier, safe whatever characters it holds. */
    fun quote(name: String) = "\"" + name.replace("\"", "\"\"") + "\""

    private val VIRTUAL_TABLE = Regex("^\\s*CREATE\\s+VIRTUAL\\s+TABLE", RegexOption.IGNORE_CASE)

    private val INTERNAL_TABLES = setOf("room_master_table", "android_metadata")

    /** Shadow tables of FTS3/4 (content, segments, segdir, docsize, stat), FTS5 (data, idx, config) and R-tree. */
    private val SHADOW_SUFFIXES = setOf("content", "segments", "segdir", "docsize", "stat", "data", "idx", "config", "node", "parent", "rowid")
}
