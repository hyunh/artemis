package hyunh.artemis.sdk.internal.storage.database

import android.database.Cursor
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY

/** The storage type of a value in a result row, as SQLite reports it. */
internal enum class SqlType { Null, Integer, Real, Text, Blob }

/** The current row of a query. Valid only inside the callback that received it. */
internal interface SqlRow {
    val columnCount: Int

    fun type(column: Int): SqlType

    fun long(column: Int): Long

    fun double(column: Int): Double

    fun text(column: Int): String

    fun blob(column: Int): ByteArray
}

/** A read-only connection to one database, opened for one request and closed right after. */
internal interface SqlConnection : AutoCloseable {
    /** Runs [sql] and hands each row to [onRow] until it returns `false` or the rows run out. */
    fun query(sql: String, onRow: (SqlRow) -> Boolean)

    override fun close()
}

/** Opens a database with the SQLite [choice] names. */
internal fun interface SqlOpener {
    fun open(path: String, choice: EngineChoice): SqlConnection
}

/** Opens with the framework's SQLite or the app's bundled SQLite, whichever was chosen. */
internal object AndroidSqlOpener : SqlOpener {
    override fun open(path: String, choice: EngineChoice): SqlConnection = when (choice) {
        EngineChoice.Framework -> FrameworkConnection.open(path)
        EngineChoice.Bundled -> BundledConnection.open(path)
        is EngineChoice.Unreadable -> throw IllegalArgumentException("Not to be opened: ${choice.problem}")
    }
}

/**
 * A connection through the Android framework's SQLite.
 *
 * Opened read-only with an error handler that does nothing. The framework's default handler deletes (renames) the
 * database file when it finds the file corrupt or not a database, even on a read-only connection; that would move the
 * app's file away.
 */
internal class FrameworkConnection private constructor(private val database: SQLiteDatabase) : SqlConnection {
    override fun query(sql: String, onRow: (SqlRow) -> Boolean) {
        database.rawQuery(sql, null).use { cursor ->
            val row = CursorRow(cursor)
            while (cursor.moveToNext()) if (!onRow(row)) break
        }
    }

    override fun close() = database.close()

    private class CursorRow(private val cursor: Cursor) : SqlRow {
        override val columnCount get() = cursor.columnCount

        override fun type(column: Int) = when (cursor.getType(column)) {
            Cursor.FIELD_TYPE_INTEGER -> SqlType.Integer
            Cursor.FIELD_TYPE_FLOAT -> SqlType.Real
            Cursor.FIELD_TYPE_STRING -> SqlType.Text
            Cursor.FIELD_TYPE_BLOB -> SqlType.Blob
            else -> SqlType.Null
        }

        override fun long(column: Int) = cursor.getLong(column)

        override fun double(column: Int) = cursor.getDouble(column)

        override fun text(column: Int): String = cursor.getString(column)

        override fun blob(column: Int): ByteArray = cursor.getBlob(column)
    }

    companion object {
        private val IgnoreCorruption = DatabaseErrorHandler { }

        fun open(path: String) = FrameworkConnection(
            SQLiteDatabase.openDatabase(
                path,
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                IgnoreCorruption,
            ),
        )
    }
}

/**
 * A connection through the SQLite the app bundles (`androidx.sqlite:sqlite-bundled`), the same native copy the app's
 * own connections use. Only used when that library is already loaded into the process; the SDK never loads it.
 *
 * The SDK compiles against the library without shipping it, so this class is touched only after
 * [BundledSqlite.usable] said yes.
 */
internal class BundledConnection private constructor(private val connection: SQLiteConnection) : SqlConnection {
    override fun query(sql: String, onRow: (SqlRow) -> Boolean) {
        connection.prepare(sql).use { statement ->
            val row = StatementRow(statement)
            while (statement.step()) if (!onRow(row)) break
        }
    }

    override fun close() = connection.close()

    private class StatementRow(private val statement: SQLiteStatement) : SqlRow {
        override val columnCount get() = statement.getColumnCount()

        override fun type(column: Int) = when (statement.getColumnType(column)) {
            SQLITE_DATA_INTEGER -> SqlType.Integer
            SQLITE_DATA_FLOAT -> SqlType.Real
            SQLITE_DATA_TEXT -> SqlType.Text
            SQLITE_DATA_BLOB -> SqlType.Blob
            else -> SqlType.Null
        }

        override fun long(column: Int) = statement.getLong(column)

        override fun double(column: Int) = statement.getDouble(column)

        override fun text(column: Int) = statement.getText(column)

        override fun blob(column: Int) = statement.getBlob(column)
    }

    companion object {
        // SQLite's fundamental datatype codes, as androidx.sqlite reports them.
        private const val SQLITE_DATA_INTEGER = 1
        private const val SQLITE_DATA_FLOAT = 2
        private const val SQLITE_DATA_TEXT = 3
        private const val SQLITE_DATA_BLOB = 4

        fun open(path: String): BundledConnection {
            val connection = BundledSQLiteDriver().open(path, SQLITE_OPEN_READONLY)
            try {
                // Wait for a writer's lock instead of failing at once. Affects this connection only.
                connection.prepare("PRAGMA busy_timeout = 2000").use { it.step() }
            } catch (t: Throwable) {
                connection.close()
                throw t
            }
            return BundledConnection(connection)
        }
    }
}

/** Whether the bundled driver can be used. Kept apart from [BundledConnection] so asking loads none of its classes. */
internal object BundledSqlite {
    /** Whether the app has the bundled driver's classes (a minified debug build may have dropped them). */
    val usable: Boolean by lazy {
        try {
            Class.forName("androidx.sqlite.driver.bundled.BundledSQLiteDriver", false, BundledSqlite::class.java.classLoader)
            Class.forName("androidx.sqlite.SQLiteConnection", false, BundledSqlite::class.java.classLoader)
            true
        } catch (_: ClassNotFoundException) {
            false
        } catch (_: LinkageError) {
            false
        }
    }
}
