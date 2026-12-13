package hyunh.artemis.core

/**
 * Messages of the database inspector: the Host reads the app's SQLite databases through the SDK.
 *
 * Every message carries the [requestId] of the request it belongs to; replies use the id of their request. The codec
 * puts all of them into the area's single envelope field, so new messages are added here and in the area's codec only.
 */
sealed interface DatabaseMessage : Message {
    val requestId: Long

    /**
     * Host → SDK. Asks for the app's databases.
     *
     * @property framework what the Host found out about the databases the framework opened, just before sending
     */
    data class ListRequest(
        override val requestId: Long,
        val framework: FrameworkDatabases = FrameworkDatabases.Unknown,
    ) : DatabaseMessage

    /** SDK → Host. The request could not be handled, for [reason] (shown in the Host as is). */
    data class Failed(override val requestId: Long, val reason: String) : DatabaseMessage, Reply

    /** SDK → Host. Reply to [ListRequest]: every database in the app's databases folder, readable or not. */
    data class Databases(override val requestId: Long, val databases: List<DatabaseFile>) : DatabaseMessage, Reply {
        override val sizeBytes: Long
            get() = databases.sumOf { database -> database.tables.sumOf { 64L + it.name.length + it.columns.size * 32L } }
    }

    /**
     * Host → SDK. Asks for up to [limit] rows of [table] in [database], from row [offset].
     *
     * @property database a [DatabaseFile.name]
     */
    data class PageRequest(
        override val requestId: Long,
        val database: String,
        val table: String,
        val offset: Long,
        val limit: Int,
        val framework: FrameworkDatabases = FrameworkDatabases.Unknown,
    ) : DatabaseMessage

    /**
     * SDK → Host. Reply to [PageRequest]. [rows] and [totalRows] were read in one statement, so they show the database
     * at the same point in time.
     *
     * @property rows each row holds one value per column, in the order of [columns]
     * @property shortened fewer rows than asked were sent, because the reply would have been too large
     */
    data class Page(
        override val requestId: Long,
        val database: String,
        val table: String,
        val engine: SqliteEngine,
        val columns: List<TableColumn>,
        val offset: Long,
        val totalRows: Long,
        val rows: List<List<SqlValue>>,
        val shortened: Boolean = false,
    ) : DatabaseMessage, Reply {
        override val sizeBytes: Long
            get() = rows.sumOf { row -> row.sumOf { it.sizeBytes } }
    }
}

/**
 * The databases the app's processes opened with the Android framework's SQLite, as the Host found out from the device.
 *
 * @property known `false` when the Host could not find out; then [pools] says nothing, not even that there are none
 * @property listedPids the app's processes whose pools are in [pools]. A process missing here (its listing failed, for
 *   example while it was frozen in the background) may hold pools that are not
 */
data class FrameworkDatabases(
    val known: Boolean,
    val pools: List<FrameworkPool> = emptyList(),
    val listedPids: List<Int> = emptyList(),
) {
    companion object {
        val Unknown = FrameworkDatabases(known = false)
    }
}

/**
 * One framework connection pool of one of the app's processes.
 *
 * @property path the database file as the framework reported it
 * @property open whether the pool had open connections (pools closed for idleness are still reported)
 * @property process name of the process holding the pool
 * @property pid id of that process
 */
data class FrameworkPool(val path: String, val open: Boolean, val process: String, val pid: Int)

/** Which SQLite a database was read with. */
enum class SqliteEngine {
    /** Not read. */
    None,

    /** The Android framework's SQLite. */
    Framework,

    /** The SQLite the app bundles (androidx.sqlite's bundled driver). */
    Bundled,
}

/** Why a database was listed without being read. */
enum class DatabaseProblem {
    None,

    /** The file is not an SQLite database, or is encrypted. */
    NotSqlite,

    /** The app loaded an SQLite library other than the framework's and androidx's bundled one. */
    OtherSqliteLibrary,

    /** The app bundles its own SQLite, and the Host could not tell which databases the framework opened. */
    EngineUnknown,

    /** The app bundles its own SQLite and has not opened this database yet, so which SQLite it uses is unknown. */
    NotOpen,

    /** The database must be read with the app's bundled SQLite, which the SDK could not use. */
    EngineUnavailable,

    /** Opening or reading the database failed. */
    ReadFailed,
}

/**
 * One file in the app's databases folder.
 *
 * @property name the file name; identifies the database in a [DatabaseMessage.PageRequest]
 * @property engine the SQLite it was read with; [SqliteEngine.None] when [problem] kept it from being read
 * @property detail details of [problem] in English, such as the other library's name or an error message
 * @property tables tables and views, empty when not read
 */
data class DatabaseFile(
    val name: String,
    val sizeBytes: Long,
    val engine: SqliteEngine,
    val problem: DatabaseProblem = DatabaseProblem.None,
    val detail: String = "",
    val tables: List<DatabaseTable> = emptyList(),
)

enum class TableKind { Table, View, Virtual }

/**
 * A table or view.
 *
 * @property internal created by Room, SQLite or Android rather than by the app, or a shadow table of a virtual table
 * @property rowCount [UNKNOWN_ROWS] when not counted
 */
data class DatabaseTable(
    val name: String,
    val kind: TableKind,
    val internal: Boolean,
    val rowCount: Long,
    val columns: List<TableColumn>,
) {
    companion object {
        const val UNKNOWN_ROWS: Long = -1
    }
}

/**
 * A column as declared.
 *
 * @property declaredType empty when no type was declared
 * @property primaryKey position in the primary key, from 1; 0 when not part of it
 */
data class TableColumn(val name: String, val declaredType: String, val notNull: Boolean, val primaryKey: Int)

/** A value as SQLite stored it. Text and blobs may hold only their beginning, with the original [length]. */
sealed interface SqlValue {
    /** Bytes the value takes in a reply, roughly. */
    val sizeBytes: Long get() = 8

    data object Null : SqlValue

    data class Integer(val value: Long) : SqlValue

    data class Real(val value: Double) : SqlValue

    /** @property length original length in characters as SQLite counts them (Unicode code points) */
    data class Text(val value: String, val length: Long = value.sqliteLength()) : SqlValue {
        val truncated: Boolean get() = length > value.sqliteLength()
        override val sizeBytes: Long get() = 8L + value.length * 3L
    }

    /** @property length original size in bytes */
    class Blob(val bytes: ByteArray, val length: Long = bytes.size.toLong()) : SqlValue {
        val truncated: Boolean get() = length > bytes.size
        override val sizeBytes: Long get() = 8L + bytes.size

        // ByteArray compares by reference, so compare the content by hand.
        override fun equals(other: Any?): Boolean = other is Blob && bytes.contentEquals(other.bytes) && length == other.length

        override fun hashCode(): Int = bytes.contentHashCode() * 31 + length.hashCode()

        override fun toString(): String = "Blob(${bytes.size} of $length bytes)"
    }
}

/** The number of Unicode code points, which is how SQLite counts the characters of a text. */
internal fun String.sqliteLength(): Long {
    var count = 0L
    var index = 0
    while (index < length) {
        index += if (this[index].isHighSurrogate() && index + 1 < length && this[index + 1].isLowSurrogate()) 2 else 1
        count++
    }
    return count
}
