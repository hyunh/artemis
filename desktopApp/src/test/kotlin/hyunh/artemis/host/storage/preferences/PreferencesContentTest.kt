package hyunh.artemis.host.storage.preferences

import com.google.protobuf.ByteString
import com.google.protobuf.CodedOutputStream
import hyunh.artemis.core.PreferencesKind
import hyunh.artemis.core.PreferencesLimits
import hyunh.artemis.core.PreferencesMessage
import hyunh.artemis.core.SharedPreferenceEntry
import hyunh.artemis.core.SharedPreferenceValue
import java.io.ByteArrayOutputStream
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class PreferencesContentTest {
    /** Writes protobuf wire bytes with the protobuf library, independent of the reader under test. */
    private fun message(write: CodedOutputStream.() -> Unit): ByteArray {
        val out = ByteArrayOutputStream()
        CodedOutputStream.newInstance(out).apply(write).flush()
        return out.toByteArray()
    }

    /** One entry of DataStore's PreferenceMap: key 1, and the Value message 2 holding [value]. */
    private fun CodedOutputStream.preference(key: String, value: CodedOutputStream.() -> Unit) {
        writeByteArray(1, message { writeString(1, key); writeByteArray(2, message(value)) })
    }

    private val preferences = StoreRef(PreferencesKind.PreferencesDataStore, "settings.preferences_pb")
    private val proto = StoreRef(PreferencesKind.ProtoDataStore, "profile.pb")

    private fun dataStore(ref: StoreRef, bytes: ByteArray) =
        contentOf(PreferencesMessage.DataStoreFile(1, ref.kind, ref.name, bytes.size.toLong(), bytes, tooLarge = false))

    @Test
    fun `FR-STO-20 a Preferences DataStore file shows every key with its value and type, sorted by key`() {
        val bytes = message {
            preference("string") { writeString(5, "한글 \"quoted\"") }
            preference("boolean") { writeBool(1, true) }
            preference("float") { writeFloat(2, 1.25f) }
            preference("int") { writeInt32(3, -42) }
            preference("long") { writeInt64(4, Long.MIN_VALUE) }
            preference("set") { writeByteArray(6, message { writeString(1, "b"); writeString(1, "a") }) }
            preference("double") { writeDouble(7, 0.1) }
            preference("bytes") { writeBytes(8, ByteString.copyFrom(byteArrayOf(0, 1, -1))) }
            preference("empty") { writeString(5, "") }
        }

        val content = assertIs<PreferencesContent.Entries>(dataStore(preferences, bytes))
        assertEquals(
            listOf(
                KeyValueEntry("boolean", StoredValue.BooleanValue(true)),
                KeyValueEntry("bytes", StoredValue.Bytes(byteArrayOf(0, 1, -1))),
                KeyValueEntry("double", StoredValue.DoubleValue(0.1)),
                KeyValueEntry("empty", StoredValue.Text("")),
                KeyValueEntry("float", StoredValue.FloatValue(1.25f)),
                KeyValueEntry("int", StoredValue.IntValue(-42)),
                KeyValueEntry("long", StoredValue.LongValue(Long.MIN_VALUE)),
                KeyValueEntry("set", StoredValue.TextSet(listOf("a", "b"))),
                KeyValueEntry("string", StoredValue.Text("한글 \"quoted\"")),
            ),
            content.entries,
        )
    }

    @Test
    fun `FR-STO-20 a value of a type added by a newer DataStore is shown as unknown, not as a broken file`() {
        val bytes = message {
            preference("new") { writeInt32(9, 1) }
            preference("old") { writeInt32(3, 1) }
        }
        val content = assertIs<PreferencesContent.Entries>(dataStore(preferences, bytes))
        assertEquals(listOf(StoredValue.Unknown(9), StoredValue.IntValue(1)), content.entries.map { it.value })
    }

    @Test
    fun `FR-STO-04 long DataStore values show their beginning and their original size`() {
        val limit = PreferencesLimits.VALUE_BYTES
        val bytes = message {
            preference("text") { writeString(5, "x".repeat(limit + 10)) }
            preference("bytes") { writeByteArray(8, ByteArray(limit + 1)) }
        }
        val values = assertIs<PreferencesContent.Entries>(dataStore(preferences, bytes)).entries.associate { it.key to it.value }
        assertEquals(StoredValue.Text("x".repeat(limit), originalBytes = limit + 10L), values["text"])
        assertEquals(StoredValue.Bytes(ByteArray(limit), originalSize = limit + 1L), values["bytes"])
    }

    @Test
    fun `FR-STO-03 FR-STO-04 a DataStore over the limit shows only its size`() {
        val reply = PreferencesMessage.DataStoreFile(1, PreferencesKind.ProtoDataStore, "big.pb", 9_000_000, ByteArray(0), tooLarge = true)
        assertEquals(PreferencesContent.TooLarge(proto.copy(name = "big.pb"), 9_000_000), contentOf(reply))
    }

    @Test
    fun `FR-STO-03 a file that is not of its kind shows only its size`() {
        // A protobuf message that is not a PreferenceMap, and bytes that are not protobuf at all.
        val notMap = message { writeInt32(1, 5) }
        assertEquals(PreferencesContent.Unreadable(preferences, notMap.size.toLong()), dataStore(preferences, notMap))
        val garbage = byteArrayOf(0x07, 0x7f, 0x00)
        assertEquals(PreferencesContent.Unreadable(proto, 3), dataStore(proto, garbage))
    }

    @Test
    fun `FR-STO-21 a Proto DataStore shows field numbers, wire types, raw values and nested messages`() {
        val bytes = message {
            writeString(1, "Hyun")
            writeSInt32(2, -19)
            writeString(3, "tag1")
            writeString(3, "tag2")
            writeByteArray(4, message { writeString(1, "Seoul"); writeSInt32(2, -123) })
            writeDouble(5, 0.5)
            writeFloat(6, 1.25f)
            writeBool(7, true)
            writeInt64(9, -1)
            writeByteArray(11, message { writeUInt32NoTag(1); writeUInt32NoTag(2); writeUInt32NoTag(300) })
            writeString(12, "")
        }

        val rows = assertIs<PreferencesContent.ProtoFields>(dataStore(proto, bytes)).rows
        fun row(id: String) = rows.single { it.id == id }

        assertEquals(listOf("1", "2", "3", "3#1", "4", "4.1", "4.2", "5", "6", "7", "9", "11", "12"), rows.map { it.id })
        assertEquals(listOf("1", "2", "3", "3", "4", "4.1", "4.2", "5", "6", "7", "9", "11", "12"), rows.map { it.path })
        assertEquals(listOf(ProtoReading.Text("Hyun"), ProtoReading.Bytes(4)), row("1").readings)
        assertEquals(WireType.LengthDelimited, row("1").wireType)

        // A varint's sign encoding is not known without the schema, so both readings are shown.
        assertEquals(listOf(ProtoReading.Scalar("int", "37"), ProtoReading.Scalar("sint", "-19")), row("2").readings)
        assertEquals(listOf("tag1", "tag2"), listOf(row("3"), row("3#1")).map { (it.readings.first() as ProtoReading.Text).value })

        // A nested message is unfolded one level deeper.
        assertEquals(listOf(ProtoReading.Message(2), ProtoReading.Bytes(10)), row("4").readings)
        assertEquals(listOf(0, 1, 1), listOf(row("4"), row("4.1"), row("4.2")).map { it.depth })
        assertEquals(ProtoReading.Text("Seoul"), row("4.1").readings.first())

        // Fixed values read as integers or floating point.
        assertEquals(ProtoReading.Scalar("double", "0.5"), row("5").readings.last())
        assertEquals(WireType.Fixed64, row("5").wireType)
        assertEquals(ProtoReading.Scalar("float", "1.25"), row("6").readings.last())
        assertEquals(WireType.Fixed32, row("6").wireType)

        // 1 may be a bool, an int or a zigzag -1.
        assertEquals(
            listOf(ProtoReading.Scalar("int", "1"), ProtoReading.Scalar("sint", "-1"), ProtoReading.Scalar("bool", "true")),
            row("7").readings,
        )
        // A negative int64 is a 10-byte varint, also readable as unsigned.
        assertEquals(listOf("int -1", "uint64 18446744073709551615"), row("9").readings.take(2).map { (it as ProtoReading.Scalar).let { s -> "${s.type} ${s.value}" } })

        // Packed varints are bytes that also read as a list of numbers.
        assertEquals(listOf(ProtoReading.Bytes(4), ProtoReading.PackedVarints(listOf(1, 2, 300), 3)), row("11").readings)
        assertEquals(ProtoReading.Text(""), row("12").readings.first())
    }

    @Test
    fun `FR-STO-21 text that also parses as a message is shown as text with the message as another reading`() {
        // A line break, a tab and 9 letters: field 1 holding 9 bytes, but also printable text.
        val bytes = message { writeString(1, "\n\tabcdefghi") }
        val rows = assertIs<PreferencesContent.ProtoFields>(dataStore(proto, bytes)).rows
        assertEquals(1, rows.size, "text is not unfolded")
        assertEquals(ProtoReading.Text("\n\tabcdefghi"), rows.single().readings.first())
        assertTrue(ProtoReading.Message(1) in rows.single().readings)
    }

    @Test
    fun `FR-STO-04 a Proto DataStore with more fields than shown says so, and deep nesting stops unfolding`() {
        val many = message { repeat(MAX_PROTO_ROWS + 5) { writeInt32(1, it) } }
        val cut = assertIs<PreferencesContent.ProtoFields>(dataStore(proto, many))
        assertEquals(MAX_PROTO_ROWS, cut.rows.size)
        assertTrue(cut.truncated)

        var deep = message { writeInt32(1, 1) }
        repeat(MAX_PROTO_DEPTH + 10) { val inner = deep; deep = message { writeByteArray(1, inner) } }
        val rows = assertIs<PreferencesContent.ProtoFields>(dataStore(proto, deep)).rows
        assertEquals(MAX_PROTO_DEPTH, rows.size)
        assertEquals(MAX_PROTO_DEPTH - 1, rows.maxOf { it.depth })
    }

    @Test
    fun `FR-STO-22 SharedPreferences values keep their types and cut sizes`() {
        val reply = PreferencesMessage.SharedPreferencesFile(
            1,
            "prefs",
            listOf(
                SharedPreferenceEntry("a", SharedPreferenceValue.Text("x", originalBytes = 100_000)),
                SharedPreferenceEntry("b", SharedPreferenceValue.IntValue(1)),
                SharedPreferenceEntry("c", SharedPreferenceValue.LongValue(2)),
                SharedPreferenceEntry("d", SharedPreferenceValue.FloatValue(3f)),
                SharedPreferenceEntry("e", SharedPreferenceValue.BooleanValue(false)),
                SharedPreferenceEntry("f", SharedPreferenceValue.StringSet(listOf("s"), originalBytes = 70_000, originalItems = 9)),
            ),
            totalEntries = 10,
        )
        assertEquals(
            PreferencesContent.Entries(
                StoreRef(PreferencesKind.SharedPreferences, "prefs"),
                listOf(
                    KeyValueEntry("a", StoredValue.Text("x", 100_000)),
                    KeyValueEntry("b", StoredValue.IntValue(1)),
                    KeyValueEntry("c", StoredValue.LongValue(2)),
                    KeyValueEntry("d", StoredValue.FloatValue(3f)),
                    KeyValueEntry("e", StoredValue.BooleanValue(false)),
                    KeyValueEntry("f", StoredValue.TextSet(listOf("s"), 70_000, 9)),
                ),
                totalEntries = 10,
            ),
            contentOf(reply),
        )
    }

    @Test
    fun `NFR-REL-05 no bytes make reading a DataStore throw`() {
        val random = Random(20261213)
        repeat(5_000) {
            val bytes = random.nextBytes(random.nextInt(0, 64))
            for (ref in listOf(preferences, proto)) dataStore(ref, bytes)
        }
    }
}
