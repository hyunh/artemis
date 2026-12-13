package hyunh.artemis.sdk.internal.storage.database

import android.content.Context
import android.os.Process
import android.system.Os
import hyunh.artemis.core.DatabaseFile
import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.DatabaseProblem
import hyunh.artemis.core.FrameworkDatabases
import hyunh.artemis.core.SqliteEngine
import hyunh.artemis.sdk.internal.storage.DatabaseReader
import hyunh.artemis.sdk.internal.storage.StorageReadException
import java.io.File
import java.io.FileInputStream

/**
 * Reads the app's SQLite databases in its databases folder, without ever changing them.
 *
 * Everything that decides how to open a database is found out again on every request, since the app may open
 * databases or load libraries at any time: the SQLite libraries in the process, the files the process holds open, and
 * what the Host found about the framework's connection pools. A connection is opened read-only for one request and
 * closed right after, so no read transaction outlives the request (a long-lived reader would keep the app's WAL from
 * being reset).
 *
 * @param directory the app's databases folder
 * @param openFiles canonical paths of the files this process holds open; `null` when they cannot be listed
 */
internal class AndroidDatabaseReader(
    private val directory: () -> File,
    private val libraries: () -> SqliteLibraries,
    private val openFiles: () -> Set<String>?,
    private val myPid: Int,
    private val opener: SqlOpener = AndroidSqlOpener,
    private val bundledUsable: () -> Boolean = { BundledSqlite.usable },
    private val canonical: (String) -> String = { File(it).canonicalPath },
) : DatabaseReader {
    override fun read(request: DatabaseMessage): DatabaseMessage = when (request) {
        is DatabaseMessage.ListRequest -> list(request)
        is DatabaseMessage.PageRequest -> page(request)
        else -> throw StorageReadException("Not a database request: ${request::class.simpleName}")
    }

    private fun list(request: DatabaseMessage.ListRequest): DatabaseMessage.Databases {
        val state = state(request.framework)
        val databases = files().map { file ->
            when (val choice = state.choose(file)) {
                is EngineChoice.Unreadable -> unreadable(file, state.problemOf(file, choice), choice.detail)
                else -> try {
                    val tables = state.open(file, choice).use { DatabaseQueries.tables(it) }
                    DatabaseFile(file.name, file.length(), choice.engine, tables = tables)
                } catch (_: NotSqliteException) {
                    unreadable(file, DatabaseProblem.NotSqlite)
                } catch (t: Throwable) {
                    unreadable(file, problemOf(t), t.describe())
                }
            }
        }
        return DatabaseMessage.Databases(request.requestId, databases)
    }

    private fun page(request: DatabaseMessage.PageRequest): DatabaseMessage.Page {
        val file = files().firstOrNull { it.name == request.database }
            ?: throw StorageReadException("The database ${request.database} is no longer in the databases folder")
        val state = state(request.framework)
        val choice = state.choose(file)
        if (choice is EngineChoice.Unreadable) throw StorageReadException(reason(choice.problem, choice.detail))
        val rows = try {
            state.open(file, choice).use { DatabaseQueries.page(it, request.table, request.offset, request.limit) }
        } catch (_: NotSqliteException) {
            throw StorageReadException(reason(DatabaseProblem.NotSqlite, ""))
        } catch (t: Throwable) {
            throw StorageReadException(if (problemOf(t) == DatabaseProblem.NotSqlite) reason(DatabaseProblem.NotSqlite, "") else t.describe())
        }
        return DatabaseMessage.Page(
            requestId = request.requestId,
            database = file.name,
            table = request.table,
            engine = choice.engine,
            columns = rows.columns,
            offset = request.offset,
            totalRows = rows.totalRows,
            rows = rows.rows,
            shortened = rows.shortened,
        )
    }

    /** The database files, without the files SQLite and others keep beside them. */
    private fun files(): List<File> = directory().listFiles().orEmpty()
        .filter { it.isFile && !isCompanion(it.name) }
        .sortedBy { it.name }

    private fun state(framework: FrameworkDatabases) = RequestState(
        EngineContext(framework, libraries(), myPid, bundledUsable),
        openFiles(),
    )

    /** What one request found out, applied to each database. */
    private inner class RequestState(private val engines: EngineContext, private val open: Set<String>?) {
        private val pathOf = HashMap<File, String>()

        private fun path(file: File) = pathOf.getOrPut(file) { canonical(file.path) }

        /** `null` when unknown. */
        private fun openHere(file: File): Boolean? = open?.let { open ->
            val path = path(file)
            COMPANION_SUFFIXES.any { "$path$it" in open } || path in open
        }

        fun choose(file: File): EngineChoice = engines.choose(path(file), canonical, openHere(file))

        /**
         * The reason to show for a database that is not opened. A file no one holds can have its first bytes checked
         * safely, so one that is not SQLite at all says so instead of waiting for the app to open it.
         */
        fun problemOf(file: File, choice: EngineChoice.Unreadable): DatabaseProblem =
            if (choice.problem == DatabaseProblem.NotOpen && openHere(file) == false && !hasSqliteHeader(file)) DatabaseProblem.NotSqlite
            else choice.problem

        /**
         * Opens [file] with [choice]. A file no one in this process holds is first checked to start like an SQLite
         * database. A held file is not read by the SDK directly: closing any handle to a file drops every lock this
         * process holds on it.
         */
        fun open(file: File, choice: EngineChoice): SqlConnection {
            if (openHere(file) == false && !hasSqliteHeader(file)) throw NotSqliteException()
            return opener.open(path(file), choice)
        }
    }

    private fun unreadable(file: File, problem: DatabaseProblem, detail: String = "") =
        DatabaseFile(file.name, file.length(), SqliteEngine.None, problem, detail)

    private class NotSqliteException : Exception()

    companion object {
        private val COMPANION_SUFFIXES = listOf("-wal", "-shm", "-journal")
        private val MASTER_JOURNAL = Regex("-mj[0-9A-Fa-f]+$")
        private val HEADER = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)

        /** Files SQLite (`-wal`, `-shm`, `-journal`), Room (`.lck`) and the framework (`.corrupt`) keep beside a database. */
        fun isCompanion(name: String) =
            COMPANION_SUFFIXES.any { name.endsWith(it) } || name.endsWith(".lck") || name.endsWith(".corrupt") ||
                MASTER_JOURNAL.containsMatchIn(name)

        /** Whether [file] starts with SQLite's header. An empty file is an empty database. */
        fun hasSqliteHeader(file: File): Boolean {
            if (file.length() == 0L) return true
            val head = ByteArray(HEADER.size)
            val read = FileInputStream(file).use { input -> input.readNBytesCompat(head) }
            return read == HEADER.size && head.contentEquals(HEADER)
        }

        private fun FileInputStream.readNBytesCompat(buffer: ByteArray): Int {
            var total = 0
            while (total < buffer.size) {
                val read = read(buffer, total, buffer.size - total)
                if (read < 0) break
                total += read
            }
            return total
        }

        /** "Not a database" from either SQLite (code 26, SQLITE_NOTADB) is the file's format, not a failure. */
        fun problemOf(t: Throwable): DatabaseProblem {
            val message = t.message.orEmpty()
            return if ("not a database" in message || "code 26" in message) DatabaseProblem.NotSqlite else DatabaseProblem.ReadFailed
        }

        private fun Throwable.describe() = "${this::class.java.simpleName}: ${message.orEmpty()}".trimEnd(' ', ':')

        private val EngineChoice.engine
            get() = when (this) {
                EngineChoice.Framework -> SqliteEngine.Framework
                EngineChoice.Bundled -> SqliteEngine.Bundled
                is EngineChoice.Unreadable -> SqliteEngine.None
            }

        /** Why a page could not be read, shown in the Host as is. */
        fun reason(problem: DatabaseProblem, detail: String): String = when (problem) {
            DatabaseProblem.None -> "The database could not be read"
            DatabaseProblem.NotSqlite -> "The file is not an SQLite database, or it is encrypted"
            DatabaseProblem.OtherSqliteLibrary ->
                "The app loaded another SQLite library ($detail), so its databases are not opened: reading them could damage them"
            DatabaseProblem.EngineUnknown ->
                "The app bundles its own SQLite, and which SQLite holds this database could not be told, so it is not opened"
            DatabaseProblem.NotOpen -> "The app bundles its own SQLite and has not opened this database yet. Refresh after the app opens it"
            DatabaseProblem.EngineUnavailable -> "The app holds this database with its bundled SQLite, which the SDK could not use"
            DatabaseProblem.ReadFailed -> detail.ifEmpty { "The database could not be read" }
        }

        /** The reader for the app of [context]. */
        fun create(context: Context): AndroidDatabaseReader {
            val scanner = SqliteLibraryScanner()
            return AndroidDatabaseReader(
                // Not Context.getDatabasePath, which creates the folder when it is missing.
                directory = { File(context.applicationInfo.dataDir, "databases") },
                libraries = scanner::scan,
                openFiles = ::openFilePaths,
                myPid = Process.myPid(),
            )
        }

        /** Canonical paths of the files this process holds open, from `/proc/self/fd`. */
        private fun openFilePaths(): Set<String>? {
            val descriptors = File("/proc/self/fd").listFiles() ?: return null
            return descriptors.mapNotNullTo(HashSet()) { fd ->
                runCatching { File(Os.readlink(fd.path)).canonicalPath }.getOrNull()
            }
        }
    }
}
