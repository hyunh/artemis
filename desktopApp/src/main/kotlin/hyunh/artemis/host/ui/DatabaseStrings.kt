package hyunh.artemis.host.ui

/**
 * The texts of the database screen, in each language. Kept apart from [Strings] so the screen's texts live with the
 * screen; [Strings] includes them, so a text missing in one language still fails to compile.
 */
interface DatabaseStrings {
    val noDatabases: String
    val selectTable: String
    val noRowSelected: String
}

object EnglishDatabaseStrings : DatabaseStrings {
    override val noDatabases = "No databases."
    override val selectTable = "Select a table on the left to see its rows."
    override val noRowSelected = "Select a row to see all of its values."
}

object KoreanDatabaseStrings : DatabaseStrings {
    override val noDatabases = "데이터베이스가 없습니다."
    override val selectTable = "왼쪽에서 테이블을 고르면 행이 보입니다."
    override val noRowSelected = "행을 고르면 모든 값이 보입니다."
}
