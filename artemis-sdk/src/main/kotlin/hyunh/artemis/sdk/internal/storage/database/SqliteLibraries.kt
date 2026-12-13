package hyunh.artemis.sdk.internal.storage.database

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The SQLite libraries loaded into this process, other than the platform's own.
 *
 * @property bundled androidx's bundled SQLite ([BUNDLED_LIBRARY]) is loaded
 * @property others any other SQLite copy (SQLCipher, requery, unknown ones), or native code whose origin could not be
 *   told; reading any database next to one of these could damage it
 */
internal data class SqliteLibraries(val bundled: Boolean, val others: List<String>) {
    companion object {
        /** The native library of `androidx.sqlite:sqlite-bundled`. */
        const val BUNDLED_LIBRARY = "libsqliteJni.so"
    }
}

/**
 * Finds the SQLite libraries loaded into this process from its memory map (`/proc/self/maps`).
 *
 * A library extracted to disk shows up by its path. A library loaded straight from an APK (not extracted, the default
 * since `extractNativeLibs=false`) shows up only as the APK with an offset; the offset is traced back to the APK's zip
 * entry. Libraries of the platform (`/system`, `/apex` and the like) are not counted: that is the framework's SQLite.
 *
 * The SDK never loads a library itself to find out.
 */
internal class SqliteLibraryScanner(
    private val maps: () -> String = { File("/proc/self/maps").readText() },
    private val apkEntries: (String) -> List<ZipEntryRange>? = ApkEntryCache()::entries,
) {
    fun scan(): SqliteLibraries {
        val loaded = mutableSetOf<String>()
        for (mapping in parseMaps(maps())) {
            val path = mapping.path
            when {
                PLATFORM_PREFIXES.any { path.startsWith(it) } -> Unit
                path.endsWith(".apk") && mapping.executable -> {
                    val entries = apkEntries(path)
                    val entry = entries?.firstOrNull { mapping.offset >= it.start && mapping.offset < it.end }
                    // Code mapped from an APK whose entry cannot be found might be any library, SQLite included.
                    loaded += entry?.name?.substringAfterLast('/') ?: "unknown code in ${path.substringAfterLast('/')}"
                }
                else -> {
                    // Only shared libraries: SQLite also maps databases' -shm files, whose names may contain "sqlite".
                    val name = path.substringAfterLast('/').substringBefore(" (deleted)")
                    if (name.endsWith(".so") || ".so." in name) loaded += name
                }
            }
        }
        val sqlite = loaded.filter { it.startsWith("unknown code") || it.isSqliteName() }
        return SqliteLibraries(
            bundled = SqliteLibraries.BUNDLED_LIBRARY in sqlite,
            others = sqlite.filter { it != SqliteLibraries.BUNDLED_LIBRARY }.sorted(),
        )
    }

    private fun String.isSqliteName() = lowercase().let { "sqlite" in it || "sqlcipher" in it }

    companion object {
        private val PLATFORM_PREFIXES = listOf("/system/", "/apex/", "/vendor/", "/product/", "/system_ext/", "/odm/")
    }
}

/** One line of `/proc/<pid>/maps` that maps a file. */
internal data class Mapping(val path: String, val offset: Long, val executable: Boolean)

/**
 * Parses `/proc/<pid>/maps`. Lines without a file path (anonymous memory, `[stack]` and the like) are skipped.
 *
 * ```
 * 7a1c2e4000-7a1c2f0000 r-xp 0012a000 fd:05 1234   /data/app/~~ab/com.example-cd/base.apk
 * ```
 */
internal fun parseMaps(text: String): List<Mapping> = text.lineSequence().mapNotNull { line ->
    val fields = line.trim().split(Regex("\\s+"), limit = 6)
    if (fields.size < 6) return@mapNotNull null
    val path = fields[5].trim()
    if (!path.startsWith("/")) return@mapNotNull null
    val offset = fields[2].toLongOrNull(16) ?: return@mapNotNull null
    Mapping(path, offset, executable = fields[1].getOrNull(2) == 'x')
}.toList()

/** Where an uncompressed zip entry's data lies in the file: from [start] (inclusive) to [end] (exclusive). */
internal data class ZipEntryRange(val name: String, val start: Long, val end: Long)

/** Reads each APK's entries once per process; APKs do not change while the process runs. */
internal class ApkEntryCache {
    private val cache = HashMap<String, List<ZipEntryRange>?>()

    @Synchronized
    fun entries(path: String): List<ZipEntryRange>? = cache.getOrPut(path) { runCatching { readStoredEntries(File(path)) }.getOrNull() }
}

/**
 * The uncompressed (stored) entries of a zip file with where their data lies, read from the central directory and
 * each entry's local header. `null` if the file is not a zip this can read (such as zip64).
 */
internal fun readStoredEntries(file: File): List<ZipEntryRange>? = RandomAccessFile(file, "r").use { zip ->
    val length = zip.length()
    val tailSize = minOf(length, 0xFFFFL + 22).toInt()
    val tail = ByteArray(tailSize).also { zip.seek(length - tailSize); zip.readFully(it) }
    val end = (tailSize - 22 downTo 0).firstOrNull { tail.int(it) == 0x06054b50 } ?: return null
    val count = tail.short(end + 10)
    val directorySize = tail.int(end + 12).toLong() and 0xFFFFFFFFL
    val directoryOffset = tail.int(end + 16).toLong() and 0xFFFFFFFFL
    if (count == 0xFFFF || directoryOffset == 0xFFFFFFFFL || directoryOffset + directorySize > length) return null
    val directory = ByteArray(directorySize.toInt()).also { zip.seek(directoryOffset); zip.readFully(it) }
    val header = ByteArray(30)
    val entries = ArrayList<ZipEntryRange>()
    var at = 0
    repeat(count) {
        if (at + 46 > directory.size || directory.int(at) != 0x02014b50) return null
        val method = directory.short(at + 10)
        val size = directory.int(at + 20).toLong() and 0xFFFFFFFFL
        val nameLength = directory.short(at + 28)
        val extraLength = directory.short(at + 30)
        val commentLength = directory.short(at + 32)
        val localOffset = directory.int(at + 42).toLong() and 0xFFFFFFFFL
        val name = String(directory, at + 46, nameLength, Charsets.UTF_8)
        if (method == 0) {
            zip.seek(localOffset)
            zip.readFully(header)
            if (header.int(0) != 0x04034b50) return null
            val start = localOffset + 30 + header.short(26) + header.short(28)
            entries += ZipEntryRange(name, start, start + size)
        }
        at += 46 + nameLength + extraLength + commentLength
    }
    entries
}

private fun ByteArray.int(at: Int) = ByteBuffer.wrap(this, at, 4).order(ByteOrder.LITTLE_ENDIAN).int

private fun ByteArray.short(at: Int) = ByteBuffer.wrap(this, at, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt() and 0xFFFF
