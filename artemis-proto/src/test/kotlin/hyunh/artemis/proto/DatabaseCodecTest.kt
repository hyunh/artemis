package hyunh.artemis.proto

import hyunh.artemis.core.Message
import hyunh.artemis.core.DatabaseMessage
import kotlin.test.Test
import kotlin.test.assertEquals

class DatabaseCodecTest {
    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private fun fromHex(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun `FR-CON-02 database messages are restored to the same value after Protobuf serialization`() {
        val samples = listOf(DatabaseMessage.ListRequest(7), DatabaseMessage.Failed(8, "Reading is turned off"))
        samples.forEach { assertEquals(it, ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(it))) }

        // Every payload of the area's oneof is covered, so a new message cannot be added without its conversion.
        val covered = samples.map { Envelope.parseFrom(ProtobufMessageCodec.encode(it)).database.payloadCase }.toSet()
        assertEquals(DatabaseEnvelope.PayloadCase.entries.toSet() - DatabaseEnvelope.PayloadCase.PAYLOAD_NOT_SET, covered)
    }

    @Test
    fun `FR-CON-02 database field numbers do not change`() {
        // Envelope field 14 holds the area's envelope. Inside it, list_request is field 1 and failed is field 2,
        // each with request_id as field 1 (and the reason as field 2).
        assertEquals("72040a020801", ProtobufMessageCodec.encode(DatabaseMessage.ListRequest(1)).toHex())
        assertEquals("720712050801120178", ProtobufMessageCodec.encode(DatabaseMessage.Failed(1, "x")).toHex())
    }

    @Test
    fun `FR-CON-02 a database message unknown to this side is ignored`() {
        // A newer peer's payload: field 9 inside the area's envelope, or an empty area envelope.
        assertEquals(Message.Unknown, ProtobufMessageCodec.decode(fromHex("72024801")))
        assertEquals(Message.Unknown, ProtobufMessageCodec.decode(fromHex("7200")))
    }
}
