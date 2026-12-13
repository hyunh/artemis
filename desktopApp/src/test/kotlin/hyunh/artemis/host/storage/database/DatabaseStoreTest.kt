package hyunh.artemis.host.storage.database

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.DatabaseFile
import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.DatabaseProblem
import hyunh.artemis.core.DatabaseTable
import hyunh.artemis.core.FrameworkDatabases
import hyunh.artemis.core.FrameworkPool
import hyunh.artemis.core.Message
import hyunh.artemis.core.SqlValue
import hyunh.artemis.core.SqliteEngine
import hyunh.artemis.core.TableColumn
import hyunh.artemis.core.TableKind
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.connection.RequestSender
import hyunh.artemis.host.storage.StorageSource
import hyunh.artemis.host.storage.StorageStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class DatabaseStoreTest {
    private val phone = Device("R3CX", DeviceState.Online, "S24+")
    private val app = AppInfo("com.example", "1.0", 1, "1.0.0")
    private val sent = mutableListOf<Message>()
    private val requests = RequestSender { sent += it; true }
    private val probed = mutableListOf<StorageSource>()
    private val pools = FrameworkDatabases(true, listOf(FrameworkPool("/data/user/0/com.example/databases/app.db", true, "com.example", 7)), listOf(7))

    private val columns = listOf(TableColumn("id", "INTEGER", true, 1))
    private fun table(name: String, rows: Long = 250) = DatabaseTable(name, TableKind.Table, internal = false, rowCount = rows, columns = columns)
    private fun databases(vararg tables: DatabaseTable) = listOf(DatabaseFile("app.db", 4096, SqliteEngine.Framework, tables = tables.toList()))

    private fun TestScope.started(): DatabaseStore {
        val store = DatabaseStore(timeout = 5.seconds, clock = { 1_000L }) { source -> probed += source; pools }
        backgroundScope.launch { store.run() }
        store.onSessionStarted(phone, app, requests, userId = 0)
        store.setVisible(true)
        runCurrent()
        return store
    }

    private fun lastId() = (sent.last() as DatabaseMessage).requestId

    private fun page(offset: Long, total: Long, rows: Int, table: String = "User") = DatabaseMessage.Page(
        lastId(), "app.db", table, SqliteEngine.Framework, columns, offset, total, List(rows) { listOf(SqlValue.Integer(offset + it)) },
    )

    @Test
    fun `FR-STO-01 the screen's first appearance reads the list, with the framework's pools found just before`() = runTest {
        started()
        assertEquals(listOf<Message>(DatabaseMessage.ListRequest(1, pools)), sent)
        assertEquals(listOf(StorageSource("R3CX", "com.example", 0)), probed)
    }

    @Test
    fun `FR-STO-11 selecting a table reads its first page and the page buttons move by a page`() = runTest {
        val store = started()
        store.onMessage(DatabaseMessage.Databases(lastId(), databases(table("User"))))
        store.selectTable("app.db", "User")
        runCurrent()
        assertEquals(DatabaseMessage.PageRequest(lastId(), "app.db", "User", 0, 100, pools), sent.last())

        store.onMessage(page(0, 250, 100))
        store.showPage(100)
        runCurrent()
        assertEquals(100, (sent.last() as DatabaseMessage.PageRequest).offset)
        store.onMessage(page(100, 250, 100))
        runCurrent()
        val state = store.state.value
        assertEquals(100, state.offset)
        assertEquals(100L, (state.page!!.rows.first().single() as SqlValue.Integer).value)
        assertEquals(StorageStatus.Idle, state.header.status)
    }

    @Test
    fun `FR-STO-02 a refresh reads the list again, then the same table and page, and keeps the selected row`() = runTest {
        val store = started()
        store.onMessage(DatabaseMessage.Databases(lastId(), databases(table("User"))))
        store.selectTable("app.db", "User")
        runCurrent()
        store.onMessage(page(0, 250, 100))
        store.showPage(200)
        runCurrent()
        store.onMessage(page(200, 250, 50))
        store.selectRow(7)
        runCurrent()

        store.refresh()
        runCurrent()
        assertIs<DatabaseMessage.ListRequest>(sent.last())
        store.onMessage(DatabaseMessage.Databases(lastId(), databases(table("User", 260))))
        runCurrent()
        assertEquals(DatabaseMessage.PageRequest(lastId(), "app.db", "User", 200, 100, pools), sent.last())
        store.onMessage(page(200, 260, 60))
        runCurrent()
        val state = store.state.value
        assertEquals(TableSelection("app.db", "User"), state.selection)
        assertEquals(260L, state.page!!.totalRows)
        assertEquals(7, state.selectedRow)
    }

    @Test
    fun `FR-STO-02 a table that is gone after a refresh is no longer selected`() = runTest {
        val store = started()
        store.onMessage(DatabaseMessage.Databases(lastId(), databases(table("User"))))
        store.selectTable("app.db", "User")
        runCurrent()
        store.onMessage(page(0, 250, 100))
        store.refresh()
        runCurrent()
        val requestsBefore = sent.size
        store.onMessage(DatabaseMessage.Databases(lastId(), databases(table("Other"))))
        runCurrent()
        assertNull(store.state.value.selection)
        assertNull(store.state.value.page)
        assertEquals(requestsBefore, sent.size)
    }

    @Test
    fun `FR-STO-11 when the table shrank below the page shown, its last page is read instead`() = runTest {
        val store = started()
        store.onMessage(DatabaseMessage.Databases(lastId(), databases(table("User"))))
        store.selectTable("app.db", "User")
        runCurrent()
        store.showPage(200)
        runCurrent()
        store.onMessage(page(200, 120, 0))
        runCurrent()
        assertEquals(100, (sent.last() as DatabaseMessage.PageRequest).offset)
        store.onMessage(page(100, 120, 20))
        runCurrent()
        assertEquals(100, store.state.value.offset)
        assertEquals(20, store.state.value.page!!.rows.size)
    }

    @Test
    fun `FR-STO-03 a table of a database that was not read is not asked for`() = runTest {
        val store = started()
        val unread = DatabaseFile("bundled.db", 4096, SqliteEngine.None, DatabaseProblem.NotOpen)
        store.onMessage(DatabaseMessage.Databases(lastId(), listOf(unread)))
        runCurrent()
        val before = sent.size
        store.selectTable("bundled.db", "User")
        runCurrent()
        assertEquals(before, sent.size)
    }

    @Test
    fun `FR-STO-14 selecting a row keeps it until another table or page is shown`() = runTest {
        val store = started()
        store.onMessage(DatabaseMessage.Databases(lastId(), databases(table("User"), table("Other"))))
        store.selectTable("app.db", "User")
        runCurrent()
        store.onMessage(page(0, 250, 100))
        store.selectRow(3)
        runCurrent()
        assertEquals(3, store.state.value.selectedRow)
        store.selectTable("app.db", "Other")
        runCurrent()
        assertNull(store.state.value.selectedRow)
    }

    @Test
    fun `FR-STO-02 a late page of a table no longer selected is ignored`() = runTest {
        val store = started()
        store.onMessage(DatabaseMessage.Databases(lastId(), databases(table("User"), table("Other"))))
        store.selectTable("app.db", "User")
        runCurrent()
        val userPage = page(0, 250, 100)
        store.selectTable("app.db", "Other")
        runCurrent()
        store.onMessage(userPage)
        runCurrent()
        assertNull(store.state.value.page)
    }

    @Test
    fun `FR-STO-10 internal tables are shown or hidden per database`() = runTest {
        val store = started()
        store.toggleInternal("app.db")
        runCurrent()
        assertEquals(setOf("app.db"), store.state.value.shownInternal)
        store.toggleInternal("app.db")
        runCurrent()
        assertEquals(emptySet(), store.state.value.shownInternal)
    }
}
