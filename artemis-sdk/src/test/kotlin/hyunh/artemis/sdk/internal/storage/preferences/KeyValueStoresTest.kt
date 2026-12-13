package hyunh.artemis.sdk.internal.storage.preferences

import hyunh.artemis.core.PreferencesFileInfo
import hyunh.artemis.core.PreferencesKind
import hyunh.artemis.core.PreferencesMessage
import hyunh.artemis.core.SharedPreferenceEntry
import hyunh.artemis.core.SharedPreferenceValue
import hyunh.artemis.sdk.internal.storage.StorageReadException
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class KeyValueStoresTest {
    private val dataDir: File = Files.createTempDirectory("app-data").toFile()
    private val dataStoreDir = File(dataDir, "files/datastore")
    private val sharedDir = File(dataDir, "shared_prefs")

    /** What the framework would return for each SharedPreferences name. */
    private val shared = mutableMapOf<String, Map<String, *>>()
    private val opened = mutableListOf<String>()

    private fun stores(limits: KeyValueStores.Limits = KeyValueStores.Limits()) =
        KeyValueStores(dataDir, { name -> opened += name; shared.getValue(name) }, limits)

    private fun write(dir: File, name: String, bytes: ByteArray) = File(dir.apply { mkdirs() }, name).apply { writeBytes(bytes) }

    @AfterTest
    fun cleanUp() {
        dataDir.deleteRecursively()
    }

    private fun list(stores: KeyValueStores = stores()) =
        assertIs<PreferencesMessage.FileList>(stores.read(PreferencesMessage.ListRequest(1))).files

    @Test
    fun `FR-STO-01 the list shows DataStore files and SharedPreferences in the app's default locations`() {
        write(dataStoreDir, "settings.preferences_pb", ByteArray(230))
        write(dataStoreDir, "profile.pb", ByteArray(87))
        write(sharedDir, "sample_prefs.xml", ByteArray(456))

        assertEquals(
            listOf(
                PreferencesFileInfo(PreferencesKind.ProtoDataStore, "profile.pb", 87),
                PreferencesFileInfo(PreferencesKind.PreferencesDataStore, "settings.preferences_pb", 230),
                PreferencesFileInfo(PreferencesKind.SharedPreferences, "sample_prefs", 456),
            ),
            list(),
        )
    }

    @Test
    fun `FR-STO-01 files that are not stores are left out of the list`() {
        // A write in progress, multi-process DataStore's lock and version files, and a SharedPreferences backup.
        write(dataStoreDir, "settings.preferences_pb", ByteArray(1))
        write(dataStoreDir, "settings.preferences_pb.tmp", ByteArray(1))
        write(dataStoreDir, "settings.preferences_pb.lock", ByteArray(0))
        write(dataStoreDir, "settings.preferences_pb.version", ByteArray(4))
        File(dataStoreDir, "nested").mkdirs()
        write(sharedDir, "prefs.xml", ByteArray(1))
        write(sharedDir, "prefs.xml.bak", ByteArray(1))
        write(sharedDir, "notes.txt", ByteArray(1))
        write(sharedDir, ".xml", ByteArray(1))

        assertEquals(listOf("settings.preferences_pb", "prefs"), list().map { it.name })
    }

    @Test
    fun `FR-STO-01 an app without stores has an empty list and nothing is created`() {
        assertEquals(emptyList(), list())
        assertEquals(emptyList(), dataDir.walkTopDown().drop(1).toList(), "reading must not create directories")
    }

    @Test
    fun `FR-STO-20 FR-STO-21 a DataStore file is sent as its bytes for the Host to interpret`() {
        val bytes = byteArrayOf(0x0a, 0x04, 0x48, 0x79, 0x75, 0x6e)
        write(dataStoreDir, "profile.pb", bytes)

        val reply = assertIs<PreferencesMessage.DataStoreFile>(
            stores().read(PreferencesMessage.FileRequest(5, PreferencesKind.ProtoDataStore, "profile.pb")),
        )
        assertEquals(5, reply.requestId)
        assertContentEquals(bytes, reply.content)
        assertEquals(6, reply.sizeBytesOnDevice)
        assertFalse(reply.tooLarge)
    }

    @Test
    fun `FR-STO-03 FR-STO-04 NFR-REL-06 a DataStore file over the limit is not read and only its size is sent`() {
        write(dataStoreDir, "big.preferences_pb", ByteArray(101))
        write(dataStoreDir, "fits.preferences_pb", ByteArray(100))
        val stores = stores(KeyValueStores.Limits(dataStoreFile = 100))

        val big = assertIs<PreferencesMessage.DataStoreFile>(
            stores.read(PreferencesMessage.FileRequest(1, PreferencesKind.PreferencesDataStore, "big.preferences_pb")),
        )
        assertTrue(big.tooLarge)
        assertEquals(0, big.content.size)
        assertEquals(101, big.sizeBytesOnDevice)

        val fits = assertIs<PreferencesMessage.DataStoreFile>(
            stores.read(PreferencesMessage.FileRequest(2, PreferencesKind.PreferencesDataStore, "fits.preferences_pb")),
        )
        assertFalse(fits.tooLarge)
        assertEquals(100, fits.content.size)
    }

    @Test
    fun `FR-STO-22 SharedPreferences are read as the app reads them, with their types and sorted by key`() {
        write(sharedDir, "sample_prefs.xml", "<map/>".toByteArray())
        shared["sample_prefs"] = mapOf(
            "string" to "<a & \"b\">",
            "empty" to "",
            "int" to -7,
            "long" to Long.MAX_VALUE,
            "float" to 1.5f,
            "boolean" to true,
            "set" to setOf("b", "a"),
        )

        val reply = assertIs<PreferencesMessage.SharedPreferencesFile>(
            stores().read(PreferencesMessage.FileRequest(3, PreferencesKind.SharedPreferences, "sample_prefs")),
        )
        assertEquals(listOf("sample_prefs"), opened)
        assertEquals(
            PreferencesMessage.SharedPreferencesFile(
                3,
                "sample_prefs",
                listOf(
                    SharedPreferenceEntry("boolean", SharedPreferenceValue.BooleanValue(true)),
                    SharedPreferenceEntry("empty", SharedPreferenceValue.Text("")),
                    SharedPreferenceEntry("float", SharedPreferenceValue.FloatValue(1.5f)),
                    SharedPreferenceEntry("int", SharedPreferenceValue.IntValue(-7)),
                    SharedPreferenceEntry("long", SharedPreferenceValue.LongValue(Long.MAX_VALUE)),
                    SharedPreferenceEntry("set", SharedPreferenceValue.StringSet(listOf("a", "b"))),
                    SharedPreferenceEntry("string", SharedPreferenceValue.Text("<a & \"b\">")),
                ),
                totalEntries = 7,
            ),
            reply,
        )
    }

    @Test
    fun `FR-STO-22 a SharedPreferences store is listed and read while the app commits, when only its backup is on disk`() {
        // During commit() the framework moves prefs.xml to prefs.xml.bak and writes a new prefs.xml.
        write(sharedDir, "prefs.xml.bak", ByteArray(5))
        write(sharedDir, "both.xml", ByteArray(3))
        write(sharedDir, "both.xml.bak", ByteArray(9))
        shared["prefs"] = mapOf("counter" to 3)

        assertEquals(
            listOf(
                PreferencesFileInfo(PreferencesKind.SharedPreferences, "both", 3),
                PreferencesFileInfo(PreferencesKind.SharedPreferences, "prefs", 5),
            ),
            list(),
        )
        val reply = assertIs<PreferencesMessage.SharedPreferencesFile>(
            stores().read(PreferencesMessage.FileRequest(1, PreferencesKind.SharedPreferences, "prefs")),
        )
        assertEquals(listOf(SharedPreferenceEntry("counter", SharedPreferenceValue.IntValue(3))), reply.entries)
    }

    @Test
    fun `FR-STO-04 a long SharedPreferences value is cut at the value limit, with its original size`() {
        write(sharedDir, "p.xml", ByteArray(1))
        // "가" is 3 bytes in UTF-8, so 4 of them do not fit in 10 bytes; the cut never splits a character.
        shared["p"] = mapOf("text" to "가가가가", "short" to "가", "set" to setOf("aaaa", "bbbb", "cccc"))

        val reply = assertIs<PreferencesMessage.SharedPreferencesFile>(
            stores(KeyValueStores.Limits(value = 10)).read(PreferencesMessage.FileRequest(1, PreferencesKind.SharedPreferences, "p")),
        )
        val values = reply.entries.associate { it.key to it.value }
        assertEquals(SharedPreferenceValue.Text("가가가", originalBytes = 12), values["text"])
        assertEquals(SharedPreferenceValue.Text("가"), values["short"])
        assertEquals(SharedPreferenceValue.StringSet(listOf("aaaa", "bbbb", "cc"), originalBytes = 12, originalItems = null), values["set"])
    }

    @Test
    fun `FR-STO-04 a string set with too many items keeps the first ones and tells how many there were`() {
        write(sharedDir, "p.xml", ByteArray(1))
        shared["p"] = mapOf("set" to setOf("aaaa", "bbbb", "cccc", "dddd"))

        val reply = assertIs<PreferencesMessage.SharedPreferencesFile>(
            stores(KeyValueStores.Limits(value = 8)).read(PreferencesMessage.FileRequest(1, PreferencesKind.SharedPreferences, "p")),
        )
        assertEquals(SharedPreferenceValue.StringSet(listOf("aaaa", "bbbb"), originalBytes = 16, originalItems = 4), reply.entries.single().value)
    }

    @Test
    fun `NFR-REL-06 a SharedPreferences reply stops at the size limit and tells how many entries there are`() {
        write(sharedDir, "big.xml", ByteArray(1))
        shared["big"] = (1..100).associate { "key%03d".format(it) to "x".repeat(10) }

        val reply = assertIs<PreferencesMessage.SharedPreferencesFile>(
            stores(KeyValueStores.Limits(reply = 170)).read(PreferencesMessage.FileRequest(1, PreferencesKind.SharedPreferences, "big")),
        )
        // Each entry is 6 bytes of key and 10 of value.
        assertEquals((1..10).map { "key%03d".format(it) }, reply.entries.map { it.key })
        assertEquals(100, reply.totalEntries)
    }

    @Test
    fun `NFR-ISO-06 only a listed store is opened, so a request cannot reach other files`() {
        write(dataStoreDir, "settings.preferences_pb.lock", ByteArray(0))
        write(dataDir, "secret.pb", ByteArray(1))
        write(sharedDir, "prefs.xml", ByteArray(1))
        shared["prefs"] = emptyMap<String, Any>()
        val stores = stores()

        for (name in listOf("settings.preferences_pb.lock", "../../secret.pb", "missing.pb")) {
            val failure = assertFailsWith<StorageReadException> {
                stores.read(PreferencesMessage.FileRequest(1, PreferencesKind.ProtoDataStore, name))
            }
            assertEquals("$name no longer exists. Refresh the list", failure.message)
        }
        // A store of another kind with the same name is not the one asked for.
        assertFailsWith<StorageReadException> { stores.read(PreferencesMessage.FileRequest(1, PreferencesKind.ProtoDataStore, "prefs")) }
        assertTrue(opened.isEmpty())
    }

    @Test
    fun `NFR-ISO-06 reading every store leaves the app's files unchanged`() {
        write(dataStoreDir, "settings.preferences_pb", byteArrayOf(1, 2, 3))
        write(dataStoreDir, "profile.pb", byteArrayOf(4, 5))
        write(dataStoreDir, "profile.pb.lock", ByteArray(0))
        write(sharedDir, "prefs.xml", "<map/>".toByteArray())
        shared["prefs"] = mapOf("a" to 1)
        fun snapshot() = dataDir.walkTopDown().filter { it.isFile }.associate {
            it.relativeTo(dataDir).path to (MessageDigest.getInstance("SHA-256").digest(it.readBytes()).toList() to it.lastModified())
        }
        val before = snapshot()

        val stores = stores()
        list(stores).forEach { stores.read(PreferencesMessage.FileRequest(2, it.kind, it.name)) }

        assertEquals(before, snapshot())
    }
}
