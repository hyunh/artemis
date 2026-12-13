package hyunh.artemis.sdk.internal.storage.preferences

import android.content.Context
import hyunh.artemis.core.PreferencesFileInfo
import hyunh.artemis.core.PreferencesKind
import hyunh.artemis.core.PreferencesLimits
import hyunh.artemis.core.PreferencesMessage
import hyunh.artemis.core.SharedPreferenceEntry
import hyunh.artemis.core.SharedPreferenceValue
import hyunh.artemis.core.cutUtf8
import hyunh.artemis.core.stringSetWithin
import hyunh.artemis.core.utf8Size
import hyunh.artemis.sdk.internal.storage.PreferencesReader
import hyunh.artemis.sdk.internal.storage.StorageReadException
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException

/** Reads the key-value stores of the app this SDK runs in. */
internal fun androidPreferencesReader(context: Context): PreferencesReader = KeyValueStores(
    // Paths are built from the data directory instead of asking the framework for them, because getFilesDir() and
    // friends create the directory when it is missing, and reading must not change the app's files.
    dataDir = context.dataDir,
    sharedPreferences = { name -> context.getSharedPreferences(name, Context.MODE_PRIVATE).all },
)

/**
 * Answers the Host's preferences requests from the app's default locations:
 *
 * - Preferences DataStore: `files/datastore/<name>.preferences_pb`
 * - Proto DataStore: the other files in `files/datastore`
 * - SharedPreferences: `shared_prefs/<name>.xml`, or its backup `<name>.xml.bak` while the app commits a change
 *
 * DataStore files are sent as bytes and the Host interprets them, so a file that does not parse fails in the Host, not
 * in the app. DataStore writes a temporary file and renames it, so the file read is always a complete version.
 *
 * SharedPreferences are read through the framework ([sharedPreferences]) rather than from the file. The file is
 * rewritten in place on every commit, so reading it directly often meets half-written XML, and it lags behind values
 * stored with `apply()`. The framework returns what the app itself reads at that moment.
 *
 * Nothing here writes to the app's files. Files are opened only by the names in a fresh listing, and never the
 * DataStore lock files: closing a file this process holds a POSIX lock on releases the lock.
 */
internal class KeyValueStores(
    private val dataDir: File,
    /** The values of the SharedPreferences named so, as the app reads them now. */
    private val sharedPreferences: (name: String) -> Map<String, *>,
    private val limits: Limits = Limits(),
) : PreferencesReader {
    /**
     * @property value the largest string or string set sent for one value, in UTF-8 bytes
     * @property reply the largest SharedPreferences reply, in UTF-8 bytes of keys and values
     * @property dataStoreFile the largest DataStore file read; larger ones are listed but not read
     */
    data class Limits(
        val value: Int = PreferencesLimits.VALUE_BYTES,
        val reply: Int = PreferencesLimits.REPLY_BYTES,
        val dataStoreFile: Int = PreferencesLimits.DATA_STORE_FILE_BYTES,
    )

    private val dataStoreDir get() = File(dataDir, "files/datastore")
    private val sharedPreferencesDir get() = File(dataDir, "shared_prefs")

    override fun read(request: PreferencesMessage): PreferencesMessage = when (request) {
        is PreferencesMessage.ListRequest -> PreferencesMessage.FileList(request.requestId, list().map { it.info })
        is PreferencesMessage.FileRequest -> readFile(request)
        else -> throw StorageReadException("Not a request: ${request::class.simpleName}")
    }

    private class Listed(val info: PreferencesFileInfo, val file: File)

    private fun list(): List<Listed> {
        val dataStores = dataStoreDir.files()
            .filterNot { file -> NOT_DATA_STORE_SUFFIXES.any { file.name.endsWith(it) } }
            .map { file ->
                val kind = if (file.name.endsWith(PREFERENCES_SUFFIX)) PreferencesKind.PreferencesDataStore else PreferencesKind.ProtoDataStore
                Listed(PreferencesFileInfo(kind, file.name, file.length()), file)
            }
        // While the app commits, the framework moves the file to "<name>.xml.bak" and writes a new one, so for a moment
        // only the backup exists. The framework then reads the backup as the store, so it is listed as the store too.
        val shared = sharedPreferencesDir.files()
            .mapNotNull { file ->
                val name = file.name.removeSuffix(BACKUP_SUFFIX).removeSuffix(XML_SUFFIX)
                val isStore = file.name == name + XML_SUFFIX || file.name == name + XML_SUFFIX + BACKUP_SUFFIX
                if (isStore && name.isNotEmpty()) name to file else null
            }
            .groupBy({ it.first }, { it.second })
            .map { (name, files) ->
                val file = files.firstOrNull { !it.name.endsWith(BACKUP_SUFFIX) } ?: files.first()
                Listed(PreferencesFileInfo(PreferencesKind.SharedPreferences, name, file.length()), file)
            }
            .sortedBy { it.info.name }
        return dataStores + shared
    }

    private fun File.files(): List<File> = listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()

    private fun readFile(request: PreferencesMessage.FileRequest): PreferencesMessage {
        // Only a store in the listing is opened, so the request can never point anywhere else.
        val listed = list().firstOrNull { it.info.kind == request.kind && it.info.name == request.name }
            ?: throw StorageReadException("${request.name} no longer exists. Refresh the list")
        return when (request.kind) {
            PreferencesKind.PreferencesDataStore, PreferencesKind.ProtoDataStore -> readDataStore(request, listed.file)
            PreferencesKind.SharedPreferences -> readSharedPreferences(request)
        }
    }

    private fun readDataStore(request: PreferencesMessage.FileRequest, file: File): PreferencesMessage.DataStoreFile {
        val content = try {
            FileInputStream(file).use { it.readAtMost(limits.dataStoreFile + 1) }
        } catch (_: FileNotFoundException) {
            throw StorageReadException("${request.name} no longer exists. Refresh the list")
        }
        val tooLarge = content.size > limits.dataStoreFile
        return PreferencesMessage.DataStoreFile(
            requestId = request.requestId,
            kind = request.kind,
            name = request.name,
            sizeBytesOnDevice = if (tooLarge) maxOf(file.length(), content.size.toLong()) else content.size.toLong(),
            content = if (tooLarge) ByteArray(0) else content,
            tooLarge = tooLarge,
        )
    }

    private fun FileInputStream.readAtMost(max: Int): ByteArray {
        var buffer = ByteArray(minOf(max, 8 * 1024))
        var size = 0
        while (size < max) {
            if (size == buffer.size) buffer = buffer.copyOf(minOf(max, buffer.size * 2))
            val read = read(buffer, size, buffer.size - size)
            if (read < 0) break
            size += read
        }
        return buffer.copyOf(size)
    }

    private fun readSharedPreferences(request: PreferencesMessage.FileRequest): PreferencesMessage.SharedPreferencesFile {
        val values = sharedPreferences(request.name)
        val entries = mutableListOf<SharedPreferenceEntry>()
        var replyBytes = 0L
        // Sorted, so which entries a cut reply leaves out does not change between reads.
        for ((key, value) in values.entries.sortedBy { it.key }) {
            val converted = convert(value) ?: continue
            val entryBytes = key.utf8Size() + converted.utf8Size()
            if (replyBytes + entryBytes > limits.reply) break
            replyBytes += entryBytes
            entries += SharedPreferenceEntry(key, converted)
        }
        return PreferencesMessage.SharedPreferencesFile(request.requestId, request.name, entries, values.size)
    }

    /** `null` for a value SharedPreferences cannot hold. */
    private fun convert(value: Any?): SharedPreferenceValue? = when (value) {
        is String -> {
            val (cut, original) = value.cutUtf8(limits.value)
            SharedPreferenceValue.Text(cut, original)
        }
        is Int -> SharedPreferenceValue.IntValue(value)
        is Long -> SharedPreferenceValue.LongValue(value)
        is Float -> SharedPreferenceValue.FloatValue(value)
        is Boolean -> SharedPreferenceValue.BooleanValue(value)
        is Set<*> -> stringSetWithin(value.filterIsInstance<String>().sorted(), limits.value)
        else -> null
    }

    private fun SharedPreferenceValue.utf8Size(): Long = when (this) {
        is SharedPreferenceValue.Text -> value.utf8Size()
        is SharedPreferenceValue.StringSet -> items.sumOf { it.utf8Size() }
        else -> 8
    }

    companion object {
        private const val PREFERENCES_SUFFIX = ".preferences_pb"
        private const val XML_SUFFIX = ".xml"
        private const val BACKUP_SUFFIX = ".bak"

        /**
         * Files DataStore keeps beside its data: the temporary file of a write, and the lock and version files of
         * multi-process DataStore. They are not stores, and the lock file must never be opened.
         */
        private val NOT_DATA_STORE_SUFFIXES = listOf(".tmp", ".lock", ".version")
    }
}
