package hyunh.artemis.host.ui

import hyunh.artemis.core.DatabaseProblem
import hyunh.artemis.core.SqliteEngine
import hyunh.artemis.core.TableKind
import java.text.NumberFormat
import java.util.Locale

/**
 * The texts of the database screen, in each language. Kept apart from [Strings] so the screen's texts live with the
 * screen; [Strings] includes them, so a text missing in one language still fails to compile.
 */
interface DatabaseStrings {
    val noDatabases: String
    val selectTable: String
    val noRowSelected: String

    /** Under the list: where databases are looked for. */
    val databasesFolderOnly: String

    /** The folded group of a database's internal tables. */
    fun internalTables(count: Int): String

    /** A table's row count in the list; `null` when it was not counted. */
    fun rowCount(rows: Long?): String

    /** What a list entry is, beside its name; `null` for a plain table. */
    fun tableKind(kind: TableKind): String?

    /** The SQLite a database was read with. */
    fun engine(engine: SqliteEngine): String

    /** Why a database was not read. [detail] comes from the SDK in English. */
    fun databaseProblem(problem: DatabaseProblem, detail: String): String

    /** The rows shown, as in "Rows 101–200 of 1,000,000". */
    fun pageRange(first: Long, last: Long, total: Long): String
    val previousPage: String
    val nextPage: String
    val noRows: String
    val readingRows: String

    /** The page holds fewer rows than asked because its values are large. */
    val pageShortened: String

    /** The table is not in the last list any more. */
    val tableGone: String

    val nullValue: String
    val emptyText: String

    /** How SQLite stored a value: NULL, integer, real, text or BLOB. */
    fun storedType(type: StoredType): String

    /** The cut text of a long value: [shown] of [total] characters. */
    fun textTruncated(shown: Long, total: Long): String

    /** The size of a text value. */
    fun characters(count: Long): String

    /** The table's columns in the details, and the row's position, as in "Row 101". */
    fun rowTitle(number: Long): String
}

/** How SQLite stored a value. */
enum class StoredType { Null, Integer, Real, Text, Blob }

private fun grouped(value: Long, locale: Locale) = NumberFormat.getIntegerInstance(locale).format(value)

object EnglishDatabaseStrings : DatabaseStrings {
    override val noDatabases = "No databases."
    override val selectTable = "Select a table on the left to see its rows."
    override val noRowSelected = "Select a row to see all of its values."
    override val databasesFolderOnly = "Only databases in the app's databases folder are shown."

    override fun internalTables(count: Int) = "Internal tables ($count)"

    override fun rowCount(rows: Long?) = when (rows) {
        null -> "? rows"
        1L -> "1 row"
        else -> "${grouped(rows, Locale.US)} rows"
    }

    override fun tableKind(kind: TableKind) = when (kind) {
        TableKind.Table -> null
        TableKind.View -> "view"
        TableKind.Virtual -> "virtual"
    }

    override fun engine(engine: SqliteEngine) = when (engine) {
        SqliteEngine.Framework -> "Android SQLite"
        SqliteEngine.Bundled -> "Bundled SQLite"
        SqliteEngine.None -> "Not read"
    }

    override fun databaseProblem(problem: DatabaseProblem, detail: String) = when (problem) {
        DatabaseProblem.None -> ""
        DatabaseProblem.NotSqlite -> "Not read: not an SQLite database, or encrypted."
        DatabaseProblem.OtherSqliteLibrary ->
            "Not read: the app loaded another SQLite library ($detail). Reading could damage the app's databases."
        DatabaseProblem.EngineUnknown ->
            "Not read: the app bundles its own SQLite, and which SQLite holds this database could not be told. " +
                "Keep the app on screen and refresh."
        DatabaseProblem.NotOpen -> "Not read: the app bundles its own SQLite and has not opened this database yet. Refresh after it does."
        DatabaseProblem.EngineUnavailable -> "Not read: the app holds this database with its bundled SQLite, which this build does not let Artemis use."
        DatabaseProblem.ReadFailed -> "Could not be read: $detail"
    }

    override fun pageRange(first: Long, last: Long, total: Long) =
        "Rows ${grouped(first, Locale.US)}–${grouped(last, Locale.US)} of ${grouped(total, Locale.US)}"

    override val previousPage = "Previous"
    override val nextPage = "Next"
    override val noRows = "No rows."
    override val readingRows = "Reading rows…"
    override val pageShortened = "Fewer rows than a page are shown, because the values are large."
    override val tableGone = "This table is no longer in the database."
    override val nullValue = "NULL"
    override val emptyText = "empty text"

    override fun storedType(type: StoredType) = when (type) {
        StoredType.Null -> "NULL"
        StoredType.Integer -> "integer"
        StoredType.Real -> "real"
        StoredType.Text -> "text"
        StoredType.Blob -> "BLOB"
    }

    override fun textTruncated(shown: Long, total: Long) =
        "Truncated: the first ${grouped(shown, Locale.US)} of ${grouped(total, Locale.US)} characters."

    override fun characters(count: Long) = if (count == 1L) "1 character" else "${grouped(count, Locale.US)} characters"

    override fun rowTitle(number: Long) = "Row ${grouped(number, Locale.US)}"
}

object KoreanDatabaseStrings : DatabaseStrings {
    override val noDatabases = "데이터베이스가 없습니다."
    override val selectTable = "왼쪽에서 테이블을 고르면 행이 보입니다."
    override val noRowSelected = "행을 고르면 모든 값이 보입니다."
    override val databasesFolderOnly = "앱의 databases 폴더에 있는 데이터베이스만 보입니다."

    override fun internalTables(count: Int) = "내부 테이블 ($count)"

    override fun rowCount(rows: Long?) = if (rows == null) "?행" else "${grouped(rows, Locale.KOREA)}행"

    override fun tableKind(kind: TableKind) = when (kind) {
        TableKind.Table -> null
        TableKind.View -> "뷰"
        TableKind.Virtual -> "가상"
    }

    override fun engine(engine: SqliteEngine) = when (engine) {
        SqliteEngine.Framework -> "Android SQLite"
        SqliteEngine.Bundled -> "앱 내장 SQLite"
        SqliteEngine.None -> "읽지 않음"
    }

    override fun databaseProblem(problem: DatabaseProblem, detail: String) = when (problem) {
        DatabaseProblem.None -> ""
        DatabaseProblem.NotSqlite -> "읽지 않음: SQLite 데이터베이스가 아니거나 암호화된 파일입니다."
        DatabaseProblem.OtherSqliteLibrary ->
            "읽지 않음: 앱이 다른 SQLite 라이브러리($detail)를 불러왔습니다. 읽으면 앱의 데이터베이스가 손상될 수 있습니다."
        DatabaseProblem.EngineUnknown ->
            "읽지 않음: 앱이 자체 SQLite를 쓰는데, 이 데이터베이스를 어느 SQLite가 열었는지 알 수 없습니다. 앱을 화면에 띄운 채 새로고침하세요."
        DatabaseProblem.NotOpen -> "읽지 않음: 앱이 자체 SQLite를 쓰고 아직 이 데이터베이스를 열지 않았습니다. 앱이 연 뒤 새로고침하세요."
        DatabaseProblem.EngineUnavailable -> "읽지 않음: 앱이 이 데이터베이스를 자체 SQLite로 열었는데, 이 빌드에서는 Artemis가 그것을 쓸 수 없습니다."
        DatabaseProblem.ReadFailed -> "읽지 못함: $detail"
    }

    override fun pageRange(first: Long, last: Long, total: Long) =
        "전체 ${grouped(total, Locale.KOREA)}행 중 ${grouped(first, Locale.KOREA)}–${grouped(last, Locale.KOREA)}행"

    override val previousPage = "이전"
    override val nextPage = "다음"
    override val noRows = "행이 없습니다."
    override val readingRows = "행을 읽는 중…"
    override val pageShortened = "값이 커서 한 페이지보다 적은 행만 보입니다."
    override val tableGone = "이 테이블은 이제 데이터베이스에 없습니다."
    override val nullValue = "NULL"
    override val emptyText = "빈 텍스트"

    override fun storedType(type: StoredType) = when (type) {
        StoredType.Null -> "NULL"
        StoredType.Integer -> "정수"
        StoredType.Real -> "실수"
        StoredType.Text -> "텍스트"
        StoredType.Blob -> "BLOB"
    }

    override fun textTruncated(shown: Long, total: Long) =
        "잘림: 전체 ${grouped(total, Locale.KOREA)}자 중 앞 ${grouped(shown, Locale.KOREA)}자만 받았습니다."

    override fun characters(count: Long) = "${grouped(count, Locale.KOREA)}자"

    override fun rowTitle(number: Long) = "${grouped(number, Locale.KOREA)}번째 행"
}
