package hyunh.artemis.proto

import hyunh.artemis.core.DatabaseFile
import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.DatabaseProblem
import hyunh.artemis.core.DatabaseTable
import hyunh.artemis.core.FrameworkDatabases
import hyunh.artemis.core.FrameworkPool
import hyunh.artemis.core.Message
import hyunh.artemis.core.SqlValue
import hyunh.artemis.core.SqliteEngine
import hyunh.artemis.core.TableColumn
import hyunh.artemis.core.TableKind
import kotlin.test.Test
import kotlin.test.assertEquals

class DatabaseCodecTest {
    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

    private fun fromHex(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    private val framework = FrameworkDatabases(
        known = true,
        pools = listOf(
            FrameworkPool("/data/user/0/com.example/databases/app.db", open = true, process = "com.example", pid = 4321),
            FrameworkPool("/data/user/0/com.example/databases/sync.db", open = false, process = "com.example:sync", pid = 4400),
        ),
        listedPids = listOf(4321, 4400),
    )

    private val columns = listOf(
        TableColumn("id", "INTEGER", notNull = true, primaryKey = 1),
        TableColumn("name", "TEXT", notNull = false, primaryKey = 0),
        TableColumn("score", "", notNull = false, primaryKey = 0),
    )

    private val samples = listOf(
        DatabaseMessage.ListRequest(7),
        DatabaseMessage.ListRequest(8, framework),
        DatabaseMessage.Failed(9, "Reading is turned off"),
        DatabaseMessage.Databases(
            10,
            listOf(
                DatabaseFile(
                    name = "app.db",
                    sizeBytes = 98_304,
                    engine = SqliteEngine.Framework,
                    tables = listOf(
                        DatabaseTable("User", TableKind.Table, internal = false, rowCount = 1_000_000, columns = columns),
                        DatabaseTable("ActiveUser", TableKind.View, internal = false, rowCount = DatabaseTable.UNKNOWN_ROWS, columns = columns),
                        DatabaseTable("Note", TableKind.Virtual, internal = false, rowCount = 3, columns = columns.take(1)),
                        DatabaseTable("room_master_table", TableKind.Table, internal = true, rowCount = 1, columns = emptyList()),
                    ),
                ),
                DatabaseFile("bundled.db", 4096, SqliteEngine.Bundled),
                DatabaseFile("secret.db", 512, SqliteEngine.None, DatabaseProblem.NotSqlite),
                DatabaseFile("cipher.db", 512, SqliteEngine.None, DatabaseProblem.OtherSqliteLibrary, "libsqlcipher.so"),
                DatabaseFile("a.db", 1, SqliteEngine.None, DatabaseProblem.EngineUnknown),
                DatabaseFile("b.db", 1, SqliteEngine.None, DatabaseProblem.NotOpen),
                DatabaseFile("c.db", 1, SqliteEngine.None, DatabaseProblem.EngineUnavailable),
                DatabaseFile("d.db", 1, SqliteEngine.None, DatabaseProblem.ReadFailed, "disk I/O error"),
            ),
        ),
        DatabaseMessage.PageRequest(11, "app.db", "User", offset = 500, limit = 100, framework = framework),
        DatabaseMessage.Page(
            requestId = 12,
            database = "app.db",
            table = "User",
            engine = SqliteEngine.Bundled,
            columns = columns,
            offset = 500,
            totalRows = 1_000_000,
            rows = listOf(
                listOf(SqlValue.Integer(-1), SqlValue.Text("Hyun \"한\" 😀"), SqlValue.Real(0.5)),
                listOf(SqlValue.Integer(Long.MAX_VALUE), SqlValue.Text(""), SqlValue.Null),
                listOf(SqlValue.Integer(3), SqlValue.Text("abc", length = 5000), SqlValue.Blob(byteArrayOf(0, -1, 2), length = 204_800)),
            ),
            shortened = true,
        ),
    )

    @Test
    fun `FR-CON-02 database messages are restored to the same value after Protobuf serialization`() {
        samples.forEach { assertEquals(it, ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(it))) }

        // Every payload of the area's oneof is covered, so a new message cannot be added without its conversion.
        val covered = samples.map { Envelope.parseFrom(ProtobufMessageCodec.encode(it)).database.payloadCase }.toSet()
        assertEquals(DatabaseEnvelope.PayloadCase.entries.toSet() - DatabaseEnvelope.PayloadCase.PAYLOAD_NOT_SET, covered)
    }

    @Test
    fun `FR-STO-12 NULL, empty text and every stored type stay distinct after serialization`() {
        val values = listOf(
            SqlValue.Null,
            SqlValue.Text(""),
            SqlValue.Integer(0),
            SqlValue.Real(0.0),
            SqlValue.Blob(ByteArray(0)),
        )
        val page = DatabaseMessage.Page(1, "a.db", "t", SqliteEngine.Framework, emptyList(), 0, 1, listOf(values))
        val decoded = ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(page)) as DatabaseMessage.Page
        assertEquals(values, decoded.rows.single())
    }

    @Test
    fun `FR-STO-04 the original length of a truncated value survives serialization`() {
        val text = SqlValue.Text("a".repeat(4096), length = 10_000)
        val blob = SqlValue.Blob(ByteArray(256), length = 3_000_000)
        val page = DatabaseMessage.Page(1, "a.db", "t", SqliteEngine.Framework, emptyList(), 0, 1, listOf(listOf(text, blob)))
        val decoded = (ProtobufMessageCodec.decode(ProtobufMessageCodec.encode(page)) as DatabaseMessage.Page).rows.single()
        assertEquals(listOf(true, true), decoded.map { (it as? SqlValue.Text)?.truncated ?: (it as SqlValue.Blob).truncated })
        assertEquals(listOf(10_000L, 3_000_000L), decoded.map { (it as? SqlValue.Text)?.length ?: (it as SqlValue.Blob).length })
    }

    @Test
    fun `FR-CON-02 database field numbers do not change`() {
        // Envelope field 14 holds the area's envelope. Inside it, list_request is field 1 and failed is field 2,
        // each with request_id as field 1 (and the reason as field 2).
        assertEquals("72040a020801", ProtobufMessageCodec.encode(DatabaseMessage.ListRequest(1)).toHex())
        assertEquals("720712050801120178", ProtobufMessageCodec.encode(DatabaseMessage.Failed(1, "x")).toHex())
        // list_request.framework is field 2: known 1, pools 2 (path 1, open 2, process 3, pid 4), listed_pids 3.
        assertEquals(
            "72170a15080112110801120a0a017010011a017120051a0105",
            ProtobufMessageCodec.encode(
                DatabaseMessage.ListRequest(
                    1,
                    FrameworkDatabases(true, listOf(FrameworkPool("p", open = true, process = "q", pid = 5)), listOf(5)),
                ),
            ).toHex(),
        )
        // page is field 5, its rows field 8, each value's integer field 1 (zigzag).
        assertEquals(
            "720a2a08080142040a020801",
            ProtobufMessageCodec.encode(
                DatabaseMessage.Page(1, "", "", SqliteEngine.None, emptyList(), 0, 0, listOf(listOf(SqlValue.Integer(-1)))),
            ).toHex(),
        )
    }

    @Test
    fun `FR-CON-02 a database message unknown to this side is ignored`() {
        // A newer peer's payload: field 9 inside the area's envelope, or an empty area envelope.
        assertEquals(Message.Unknown, ProtobufMessageCodec.decode(fromHex("72024801")))
        assertEquals(Message.Unknown, ProtobufMessageCodec.decode(fromHex("7200")))
    }
}
