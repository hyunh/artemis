package hyunh.artemis.sdk.internal.storage.database

import hyunh.artemis.core.DatabaseProblem
import hyunh.artemis.core.FrameworkDatabases

/** Which SQLite to open a database with, or why it must not be opened. */
internal sealed interface EngineChoice {
    data object Framework : EngineChoice

    data object Bundled : EngineChoice

    data class Unreadable(val problem: DatabaseProblem, val detail: String = "") : EngineChoice
}

/**
 * What is known, at the moment of a request, about which SQLite holds the app's databases.
 *
 * Opening a database with a different SQLite copy than the one the app holds it with, in the same process, can damage
 * it: each copy believes it is alone and rebuilds the shared WAL index. So a database is opened only with the copy the
 * app uses for it, and when that cannot be told, it is not opened.
 *
 * @param framework what the Host found about the framework's connection pools in the app's processes
 * @param libraries the SQLite libraries loaded into this process
 * @param myPid this process, to tell its pools from those of the app's other processes
 * @param bundledUsable whether the bundled driver's classes can be used from the SDK
 */
internal class EngineContext(
    private val framework: FrameworkDatabases,
    private val libraries: SqliteLibraries,
    private val myPid: Int,
    private val bundledUsable: () -> Boolean,
) {
    /** Pools of this process; `null` when the Host could not list this process, so they are unknown. */
    private val myPools = if (framework.known && myPid in framework.listedPids) framework.pools.filter { it.pid == myPid } else null

    /**
     * The rule for one database. The first rule that matches decides.
     *
     * @param path the database file's canonical path
     * @param canonical turns a path the framework reported into a canonical path, to compare with [path]
     * @param openHere whether this process holds the database's file (or its `-wal`/`-shm`) open right now; `null` when
     *   that could not be found out
     */
    fun choose(path: String, canonical: (String) -> String, openHere: Boolean?): EngineChoice {
        // Any other copy in the process may hold any database, and its name says nothing about which.
        if (libraries.others.isNotEmpty()) {
            return EngineChoice.Unreadable(DatabaseProblem.OtherSqliteLibrary, libraries.others.joinToString())
        }
        // Without a second copy in the process, the framework's SQLite is the only one that can hold the database.
        if (!libraries.bundled) return EngineChoice.Framework
        val pools = myPools ?: return EngineChoice.Unreadable(DatabaseProblem.EngineUnknown)
        if (pools.any { it.open && canonical(it.path) == path }) return EngineChoice.Framework
        if (openHere == null) return EngineChoice.Unreadable(DatabaseProblem.EngineUnknown)
        // Held open in this process, but not by the framework: by the bundled copy.
        if (openHere) {
            return if (bundledUsable()) EngineChoice.Bundled else EngineChoice.Unreadable(DatabaseProblem.EngineUnavailable)
        }
        // Not held in this process. Another of the app's processes holds it with the framework, so reading it with the
        // framework here puts no second copy next to anything.
        if (framework.pools.any { it.open && canonical(it.path) == path }) return EngineChoice.Framework
        return EngineChoice.Unreadable(DatabaseProblem.NotOpen)
    }
}
