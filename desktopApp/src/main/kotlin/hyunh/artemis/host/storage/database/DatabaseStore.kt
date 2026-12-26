package hyunh.artemis.host.storage.database

import hyunh.artemis.core.DatabaseFile
import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.DatabaseProblem
import hyunh.artemis.core.DatabaseTable
import hyunh.artemis.core.FrameworkDatabases
import hyunh.artemis.core.Message
import hyunh.artemis.core.SdkFeature
import hyunh.artemis.core.StorageTimeouts
import hyunh.artemis.host.storage.StorageActions
import hyunh.artemis.host.storage.StorageHeader
import hyunh.artemis.host.storage.StorageSource
import hyunh.artemis.host.storage.StorageStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.time.Duration

/** A table or view of a database, as the user picked it. */
data class TableSelection(val database: String, val table: String)

/**
 * The state of the database screen.
 *
 * @property databases what the last list said; `null` before the first list arrived
 * @property selection the table whose rows are shown
 * @property offset the first row of the page shown, or asked for
 * @property page the rows of [selection] last read; may be from before a refresh while the new page is read
 * @property selectedRow index in [page]'s rows of the row whose values are shown in full
 * @property shownInternal databases whose internal tables are shown
 */
data class DatabaseState(
    val header: StorageHeader = StorageHeader(),
    val databases: List<DatabaseFile>? = null,
    val selection: TableSelection? = null,
    val offset: Long = 0,
    val page: DatabaseMessage.Page? = null,
    val selectedRow: Int? = null,
    val shownInternal: Set<String> = emptySet(),
) {
    /** The listed table of [selection], if it is still there. */
    val selectedTable: DatabaseTable?
        get() = selection?.let { selection -> databases?.firstOrNull { it.name == selection.database }?.tables?.firstOrNull { it.name == selection.table } }
}

/** What the user can do on the database screen. */
interface DatabaseActions : StorageActions {
    /** Shows the rows of [table] in [database] from the first page. */
    fun selectTable(database: String, table: String) {}

    /** Shows the page that starts at row [offset] of the selected table. */
    fun showPage(offset: Long) {}

    /** Shows all values of the row at [index] of the page, or none. */
    fun selectRow(index: Int?) {}

    /** Shows or hides the internal tables of [database]. */
    fun toggleInternal(database: String) {}

    companion object {
        /** Does nothing. */
        val None = object : DatabaseActions {}
    }
}

/**
 * Reads the app's databases through the SDK and keeps what was read in memory.
 *
 * A refresh reads the list, then the page shown, if its table is still there; the selection and the page position stay.
 *
 * @param framework finds out, just before each request, which databases the framework's SQLite holds in the app
 */
class DatabaseStore(
    val timeout: Duration = StorageTimeouts.RESPONSE,
    clock: () -> Long = System::currentTimeMillis,
    private val framework: suspend (StorageSource) -> FrameworkDatabases = { FrameworkDatabases.Unknown },
) : StorageStore(timeout, clock), DatabaseActions {
    private val _state = MutableStateFlow(DatabaseState())
    val state: StateFlow<DatabaseState> = _state.asStateFlow()

    private var current = DatabaseState()

    override val feature = SdkFeature.Database

    override fun accepts(message: Message) = message is DatabaseMessage

    override fun requestIdOf(reply: Message) = (reply as DatabaseMessage).requestId

    override fun failureReason(reply: Message) = (reply as? DatabaseMessage.Failed)?.reason

    override fun refreshRequest(requestId: Long): Message = DatabaseMessage.ListRequest(requestId)

    override suspend fun complete(message: Message, source: StorageSource): Message = when (message) {
        is DatabaseMessage.ListRequest -> message.copy(framework = framework(source))
        is DatabaseMessage.PageRequest -> message.copy(framework = framework(source))
        else -> message
    }

    override fun CoroutineScope.receive(reply: Message) {
        when (reply) {
            is DatabaseMessage.Databases -> {
                current = current.copy(databases = reply.databases)
                val selection = current.selection
                if (selection != null && readable(selection)) {
                    requestPage(selection, current.offset)
                } else {
                    current = current.copy(selection = null, offset = 0, page = null, selectedRow = null)
                }
            }
            is DatabaseMessage.Page -> {
                val selection = current.selection ?: return
                if (selection != TableSelection(reply.database, reply.table)) return
                val last = if (reply.totalRows > 0) (reply.totalRows - 1) / PAGE_ROWS * PAGE_ROWS else 0
                if (reply.rows.isEmpty() && reply.offset > last) {
                    // The table shrank below the page shown: show its last page instead.
                    current = current.copy(offset = last)
                    requestPage(selection, last)
                    return
                }
                current = current.copy(
                    offset = reply.offset,
                    page = reply,
                    selectedRow = current.selectedRow?.takeIf { it < reply.rows.size },
                )
            }
            else -> Unit
        }
    }

    override fun selectTable(database: String, table: String) = enqueue {
        val selection = TableSelection(database, table)
        if (selection == current.selection) return@enqueue
        current = current.copy(selection = selection, offset = 0, page = null, selectedRow = null)
        if (readable(selection)) requestPage(selection, 0)
        publish()
    }

    override fun showPage(offset: Long) = enqueue {
        val selection = current.selection ?: return@enqueue
        val start = offset.coerceAtLeast(0)
        current = current.copy(offset = start, selectedRow = null)
        requestPage(selection, start)
        publish()
    }

    override fun selectRow(index: Int?) = enqueue {
        current = current.copy(selectedRow = index)
        publish()
    }

    override fun toggleInternal(database: String) = enqueue {
        val shown = current.shownInternal
        current = current.copy(shownInternal = if (database in shown) shown - database else shown + database)
        publish()
    }

    private fun CoroutineScope.requestPage(selection: TableSelection, offset: Long) {
        request { id -> DatabaseMessage.PageRequest(id, selection.database, selection.table, offset, PAGE_ROWS) }
    }

    /** Whether the list says [selection]'s database was read and still has that table. */
    private fun readable(selection: TableSelection): Boolean {
        val database = current.databases?.firstOrNull { it.name == selection.database } ?: return false
        return database.problem == DatabaseProblem.None && database.tables.any { it.name == selection.table }
    }

    override fun clear() {
        current = DatabaseState()
    }

    override fun publish() {
        current = current.copy(header = header())
        _state.value = current
    }

    companion object {
        /** Rows asked for per page. */
        const val PAGE_ROWS = 100
    }
}
