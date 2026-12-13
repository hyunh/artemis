package hyunh.artemis.host.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.use
import hyunh.artemis.core.DatabaseFile
import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.DatabaseProblem
import hyunh.artemis.core.DatabaseTable
import hyunh.artemis.core.SqlValue
import hyunh.artemis.core.SqliteEngine
import hyunh.artemis.core.TableColumn
import hyunh.artemis.core.TableKind
import hyunh.artemis.host.storage.StorageHeader
import hyunh.artemis.host.storage.StorageStatus
import hyunh.artemis.host.storage.database.DatabaseActions
import hyunh.artemis.host.storage.database.DatabaseState
import hyunh.artemis.host.storage.database.TableSelection
import kotlin.test.Test

/** Draws the database screen with read data into an offscreen scene to catch errors that only show when drawing. */
class DatabaseRenderTest {
    private val columns = listOf(
        TableColumn("id", "INTEGER", true, 1),
        TableColumn("name", "TEXT", false, 0),
        TableColumn("score", "REAL", false, 0),
        TableColumn("avatar", "BLOB", false, 0),
        TableColumn("note", "", false, 0),
    )

    private val databases = listOf(
        DatabaseFile(
            "app.db", 98_304, SqliteEngine.Framework,
            tables = listOf(
                DatabaseTable("User", TableKind.Table, false, 1_000_000, columns),
                DatabaseTable("ActiveUser", TableKind.View, false, DatabaseTable.UNKNOWN_ROWS, columns),
                DatabaseTable("Note", TableKind.Virtual, false, 3, columns.take(1)),
                DatabaseTable("room_master_table", TableKind.Table, true, 1, emptyList()),
                DatabaseTable("Note_segdir", TableKind.Table, true, 0, emptyList()),
            ),
        ),
        DatabaseFile("bundled.db", 4096, SqliteEngine.Bundled, tables = listOf(DatabaseTable("Ledger", TableKind.Table, false, 10, columns))),
    ) + DatabaseProblem.entries.filter { it != DatabaseProblem.None }.map {
        DatabaseFile("${it.name}.db", 512, SqliteEngine.None, it, "libsqlcipher.so")
    }

    private val page = DatabaseMessage.Page(
        1, "app.db", "User", SqliteEngine.Framework, columns, 100, 1_000_000,
        List(100) { row ->
            listOf(
                SqlValue.Integer(100L + row),
                if (row % 3 == 0) SqlValue.Text("") else SqlValue.Text("이름 \"$row\"\n두 번째 줄 " + "x".repeat(row * 50), length = 10_000),
                if (row % 2 == 0) SqlValue.Null else SqlValue.Real(row / 3.0),
                SqlValue.Blob(ByteArray(256) { it.toByte() }, length = 204_800),
                SqlValue.Text("NULL"),
            )
        },
        shortened = true,
    )

    private fun draw(state: DatabaseState) {
        for (language in Language.entries) {
            ImageComposeScene(1440, 860).use { scene ->
                scene.setContent {
                    MaterialTheme {
                        CompositionLocalProvider(LocalStrings provides language.strings) {
                            DatabaseScreen(state, DatabaseActions.None, PaneWidths())
                        }
                    }
                }
                scene.render()
            }
        }
    }

    @Test
    fun `FR-STO-10 FR-STO-11 FR-STO-14 the list, a page and a row's details draw in both languages`() {
        val selection = TableSelection("app.db", "User")
        val read = DatabaseState(StorageHeader(readAtMs = 1_000), databases, selection, 100, page, selectedRow = 1, shownInternal = setOf("app.db"))
        draw(read)
        draw(read.copy(selectedRow = 0))
        // Reading the page, an empty page, a table that is gone, nothing selected, and no databases.
        draw(read.copy(header = StorageHeader(StorageStatus.Reading(2)), page = null, selectedRow = null))
        draw(read.copy(page = page.copy(offset = 0, totalRows = 0, rows = emptyList()), selectedRow = null))
        draw(read.copy(selection = TableSelection("app.db", "Gone")))
        draw(DatabaseState(databases = databases))
        draw(DatabaseState(databases = emptyList()))
        draw(DatabaseState())
    }
}
