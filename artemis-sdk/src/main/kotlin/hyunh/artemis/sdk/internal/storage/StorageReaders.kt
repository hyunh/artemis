package hyunh.artemis.sdk.internal.storage

import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.PreferencesMessage

/** A failure whose reason can be shown in the Host as is. */
internal class StorageReadException(message: String) : Exception(message)

/**
 * Answers the Host's database requests by reading the app's SQLite databases.
 *
 * Called on the session's storage thread, one request at a time. Throws on failure; the message of a
 * [StorageReadException] becomes the reason shown in the Host. It must never change the app's files.
 */
internal fun interface DatabaseReader {
    fun read(request: DatabaseMessage): DatabaseMessage

    companion object {
        /** Answers every request with a failure. Used where databases cannot be read (tests, etc.). */
        val Unsupported = DatabaseReader { throw StorageReadException("Reading databases is not supported by this SDK") }
    }
}

/**
 * Answers the Host's preferences requests by reading the app's key-value stores (Preferences DataStore, Proto
 * DataStore and SharedPreferences).
 *
 * Called on the session's storage thread, one request at a time. Throws on failure; the message of a
 * [StorageReadException] becomes the reason shown in the Host. It must never change the app's files.
 */
internal fun interface PreferencesReader {
    fun read(request: PreferencesMessage): PreferencesMessage

    companion object {
        /** Answers every request with a failure. Used where key-value stores cannot be read (tests, etc.). */
        val Unsupported = PreferencesReader { throw StorageReadException("Reading preferences is not supported by this SDK") }
    }
}
