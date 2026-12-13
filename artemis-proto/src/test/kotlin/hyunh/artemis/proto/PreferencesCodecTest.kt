package hyunh.artemis.proto

import hyunh.artemis.core.Message
import hyunh.artemis.core.PreferencesFileInfo
import hyunh.artemis.core.PreferencesKind
import hyunh.artemis.core.PreferencesMessage
import hyunh.artemis.core.SharedPreferenceEntry
import hyunh.artemis.core.SharedPreferenceValue
import kotlin.test.Test
import kotlin.test.assertEquals

class PreferencesCodecTest {
    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private fun fromHex(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private val samples = listOf(
        PreferencesMessage.ListRequest(7),
        PreferencesMessage.Failed(8, "Reading is turned off"),
        PreferencesMessage.Files(
            9,
            listOf(
                PreferencesFileInfo(PreferencesKind.PreferencesDataStore, "settings.preferences_pb", 230),
                PreferencesFileInfo(PreferencesKind.ProtoDataStore, "profile.pb", 87),
                PreferencesFileInfo(PreferencesKind.SharedPreferences, "sample_prefs", 456),
            ),
        ),
        PreferencesMessage.FileRequest(10, PreferencesKind.SharedPreferences, "sample_prefs"),
        PreferencesMessage.DataStoreFile(11, PreferencesKind.ProtoDataStore, "profile.pb", 3, byteArrayOf(8, 1, 0), tooLarge = false),
        PreferencesMessage.DataStoreFile(12, PreferencesKind.PreferencesDataStore, "big.preferences_pb", 9_000_000, ByteArray(0), tooLarge = true),
        PreferencesMessage.SharedPreferencesFile(
            13,
            "sample_prefs",
            listOf(
                SharedPreferenceEntry("text", SharedPreferenceValue.Text("")),
                SharedPreferenceEntry("cut", SharedPreferenceValue.Text("abc", originalBytes = 100_000)),
                SharedPreferenceEntry("int", SharedPreferenceValue.IntValue(-1)),
                SharedPreferenceEntry("long", SharedPreferenceValue.LongValue(Long.MIN_VALUE)),
                SharedPreferenceEntry("float", SharedPreferenceValue.FloatValue(1.25f)),
                SharedPreferenceEntry("bool", SharedPreferenceValue.BooleanValue(false)),
                SharedPreferenceEntry("set", SharedPreferenceValue.StringSet(listOf("a", "b"))),
                SharedPreferenceEntry("set-cut", SharedPreferenceValue.StringSet(listOf("a"), originalBytes = 70_000, originalItems = 3)),
            ),
            totalEntries = 20,
        ),
    )

    @Test
    fun `FR-CON-02 FR-STO-20 FR-STO-21 FR-STO-22 preferences messages are restored to the same value after Protobuf serialization`() {
        samples.forEach { assertEquals(it, ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(it))) }

        // Every payload of the area's oneof is covered, so a new message cannot be added without its conversion.
        val covered = samples.map { Envelope.parseFrom(ProtobufMessageCodec.encode(it)).preferences.payloadCase }.toSet()
        assertEquals(PreferencesEnvelope.PayloadCase.entries.toSet() - PreferencesEnvelope.PayloadCase.PAYLOAD_NOT_SET, covered)

        // Every value type is covered too.
        val values = samples.filterIsInstance<PreferencesMessage.SharedPreferencesFile>()
            .flatMap { file -> file.entries.map { Envelope.parseFrom(ProtobufMessageCodec.encode(file)) } }
            .flatMap { it.preferences.sharedPreferencesFile.entriesList.map { entry -> entry.valueCase } }
            .toSet()
        val cases = hyunh.artemis.proto.SharedPreferenceEntry.ValueCase.entries.toSet()
        assertEquals(cases - hyunh.artemis.proto.SharedPreferenceEntry.ValueCase.VALUE_NOT_SET, values)
    }

    @Test
    fun `FR-CON-02 preferences field numbers do not change`() {
        // Envelope field 15 holds the area's envelope. Inside it, list_request is field 1 and failed is field 2,
        // each with request_id as field 1 (and the reason as field 2).
        assertEquals("7a040a020801", ProtobufMessageCodec.encode(PreferencesMessage.ListRequest(1)).toHex())
        assertEquals("7a0712050801120178", ProtobufMessageCodec.encode(PreferencesMessage.Failed(1, "x")).toHex())
        // file_request is field 4: request_id 1, kind 2 (SHARED_PREFERENCES = 3), name 3.
        assertEquals(
            "7a092207080110031a0170",
            ProtobufMessageCodec.encode(PreferencesMessage.FileRequest(1, PreferencesKind.SharedPreferences, "p")).toHex(),
        )
        // files is field 3: request_id 1, then each store (kind 1, name 2, size_bytes 3) as field 2.
        assertEquals(
            "7a0d1a0b0801120708031201701802",
            ProtobufMessageCodec.encode(
                PreferencesMessage.Files(1, listOf(PreferencesFileInfo(PreferencesKind.SharedPreferences, "p", 2))),
            ).toHex(),
        )
        // data_store_file is field 5: request_id 1, kind 2 (PROTO_DATA_STORE = 2), name 3, size_bytes 4, content 5,
        // too_large 6 (false, so not written).
        assertEquals(
            "7a0e2a0c080110021a017020012a0108",
            ProtobufMessageCodec.encode(
                PreferencesMessage.DataStoreFile(1, PreferencesKind.ProtoDataStore, "p", 1, byteArrayOf(8), tooLarge = false),
            ).toHex(),
        )
        // shared_preferences_file is field 6: request_id 1, name 2, entries 3 (key 1, int_value 3 as sint32), total_entries 4.
        assertEquals(
            "7a10320e08011201701a050a016b18012001",
            ProtobufMessageCodec.encode(
                PreferencesMessage.SharedPreferencesFile(1, "p", listOf(SharedPreferenceEntry("k", SharedPreferenceValue.IntValue(-1))), 1),
            ).toHex(),
        )
    }

    @Test
    fun `FR-CON-02 a preferences message unknown to this side is ignored`() {
        // A newer peer's payload: field 9 inside the area's envelope, or an empty area envelope.
        assertEquals(Message.Unknown, ProtobufMessageCodec.decode(fromHex("7a024801")))
        assertEquals(Message.Unknown, ProtobufMessageCodec.decode(fromHex("7a00")))
        // A request for a kind this side does not know (kind 9).
        assertEquals(Message.Unknown, ProtobufMessageCodec.decode(fromHex("7a092207080110091a0170")))
    }

    @Test
    fun `FR-CON-02 stores and values of kinds unknown to this side are left out`() {
        val list = PreferencesMessage.Files(1, listOf(PreferencesFileInfo(PreferencesKind.ProtoDataStore, "a.pb", 1)))
        val envelope = Envelope.parseFrom(ProtobufMessageCodec.encode(list)).copy {
            preferences = preferences.copy { files = files.copy { files += preferencesFileInfo { kindValue = 9; name = "new" } } }
        }
        assertEquals(list, ProtobufMessageCodec.decode(envelope.toByteArray()))

        val file = PreferencesMessage.SharedPreferencesFile(2, "p", listOf(SharedPreferenceEntry("a", SharedPreferenceValue.IntValue(1))), 2)
        // An entry whose value is in a field this side does not know reads as having no value.
        val withUnknown = Envelope.parseFrom(ProtobufMessageCodec.encode(file)).copy {
            preferences = preferences.copy { sharedPreferencesFile = sharedPreferencesFile.copy { entries += sharedPreferenceEntry { key = "b" } } }
        }
        assertEquals(file, ProtobufMessageCodec.decode(withUnknown.toByteArray()))
    }
}
