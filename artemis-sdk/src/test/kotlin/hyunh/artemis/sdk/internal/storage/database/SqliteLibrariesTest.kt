package hyunh.artemis.sdk.internal.storage.database

import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class SqliteLibrariesTest {
    private val dir = createTempDirectory("apk").toFile()

    @AfterTest
    fun tearDown() {
        dir.deleteRecursively()
    }

    private val apk = "/data/app/~~ab/com.example-cd/base.apk"

    private fun scan(maps: String, entries: List<ZipEntryRange>? = emptyList()) =
        SqliteLibraryScanner(maps = { maps }, apkEntries = { entries }).scan()

    @Test
    fun `NFR-ISO-06 the platform SQLite is not counted as a second copy`() {
        val maps = """
            7a1c000000-7a1c100000 r-xp 00000000 fd:05 11 /system/lib64/libsqlite.so
            7a1d000000-7a1d100000 r-xp 00000000 fd:05 12 /apex/com.android.runtime/lib64/bionic/libc.so
            7a1e000000-7a1e100000 rw-p 00000000 00:00 0 [anon:dalvik-main space]
            7a1f000000-7a1f100000 rw-s 00000000 fd:05 13 /data/user/0/com.example/databases/sqlite_cache.db-shm
        """.trimIndent()
        assertEquals(SqliteLibraries(bundled = false, others = emptyList()), scan(maps))
    }

    @Test
    fun `NFR-ISO-06 SQLite libraries extracted to disk are found by name`() {
        val maps = """
            7a1c000000-7a1c100000 r-xp 00000000 fd:05 11 /data/app/~~ab/com.example-cd/lib/arm64/libsqliteJni.so
            7a1d000000-7a1d100000 r-xp 00000000 fd:05 12 /data/app/~~ab/com.example-cd/lib/arm64/libsqlcipher.so
            7a1e000000-7a1e100000 r-xp 00000000 fd:05 12 /data/app/~~ab/com.example-cd/lib/arm64/libimage.so
        """.trimIndent()
        assertEquals(SqliteLibraries(bundled = true, others = listOf("libsqlcipher.so")), scan(maps))
    }

    @Test
    fun `NFR-ISO-06 SQLite libraries loaded straight from the APK are found through the zip entry at the offset`() {
        val entries = listOf(
            ZipEntryRange("lib/arm64-v8a/libimage.so", 0x1000, 0x5000),
            ZipEntryRange("lib/arm64-v8a/libsqliteJni.so", 0x8000, 0x90000),
        )
        val maps = """
            7a1c000000-7a1c100000 r--p 00008000 fd:05 11 $apk
            7a1c100000-7a1c200000 r-xp 0000c000 fd:05 11 $apk
            7a1d000000-7a1d100000 r-xp 00002000 fd:05 11 $apk
        """.trimIndent()
        assertEquals(SqliteLibraries(bundled = true, others = emptyList()), scan(maps, entries))
    }

    @Test
    fun `FR-STO-03 code mapped from an APK that cannot be traced to an entry counts as another SQLite`() {
        val maps = "7a1c100000-7a1c200000 r-xp 00100000 fd:05 11 $apk"
        assertEquals(listOf("unknown code in base.apk"), scan(maps, emptyList()).others)
        assertEquals(listOf("unknown code in base.apk"), scan(maps, entries = null).others)
    }

    @Test
    fun `NFR-ISO-06 the data range of stored zip entries is read from the archive`() {
        val payload = ByteArray(5000) { it.toByte() }
        val zip = File(dir, "base.apk")
        ZipOutputStream(zip.outputStream()).use { out ->
            out.putNextEntry(ZipEntry("classes.dex"))
            out.write(ByteArray(300) { 1 })
            out.closeEntry()
            val stored = ZipEntry("lib/arm64-v8a/libsqliteJni.so").apply {
                method = ZipEntry.STORED
                size = payload.size.toLong()
                crc = CRC32().apply { update(payload) }.value
                extra = ByteArray(12) // Alignment padding as zipalign adds.
            }
            out.putNextEntry(stored)
            out.write(payload)
            out.closeEntry()
        }
        val entries = assertNotNull(readStoredEntries(zip))
        val entry = entries.single()
        assertEquals("lib/arm64-v8a/libsqliteJni.so", entry.name)
        assertEquals(payload.size.toLong(), entry.end - entry.start)
        val bytes = zip.readBytes()
        assertEquals(payload.toList(), bytes.copyOfRange(entry.start.toInt(), entry.end.toInt()).toList())
    }
}
