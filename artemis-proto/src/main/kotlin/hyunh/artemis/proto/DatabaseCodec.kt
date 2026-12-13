package hyunh.artemis.proto

import com.google.protobuf.ByteString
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

/** Converts the database inspector's messages to and from [DatabaseEnvelope], the area's single envelope field. */
internal object DatabaseCodec {
    fun encode(message: DatabaseMessage): DatabaseEnvelope = when (message) {
        is DatabaseMessage.ListRequest -> databaseEnvelope {
            listRequest = databaseListRequest {
                requestId = message.requestId
                // Left out when unknown, which is how an older Host's request reads too.
                if (message.framework.known) framework = message.framework.toProto()
            }
        }
        is DatabaseMessage.Failed -> databaseEnvelope {
            failed = databaseFailed {
                requestId = message.requestId
                reason = message.reason
            }
        }
        is DatabaseMessage.Databases -> databaseEnvelope {
            list = databaseList {
                requestId = message.requestId
                databases += message.databases.map { it.toProto() }
            }
        }
        is DatabaseMessage.PageRequest -> databaseEnvelope {
            pageRequest = tablePageRequest {
                requestId = message.requestId
                database = message.database
                table = message.table
                offset = message.offset
                limit = message.limit
                if (message.framework.known) framework = message.framework.toProto()
            }
        }
        is DatabaseMessage.Page -> databaseEnvelope {
            page = tablePage {
                requestId = message.requestId
                database = message.database
                table = message.table
                engine = message.engine.toProto()
                columns += message.columns.map { it.toProto() }
                offset = message.offset
                totalRows = message.totalRows
                rows += message.rows.map { row -> tableRow { values += row.map { it.toProto() } } }
                shortened = message.shortened
            }
        }
    }

    /** [Message.Unknown] for a payload this side does not know, added by a newer peer. */
    fun decode(envelope: DatabaseEnvelope): Message = when (envelope.payloadCase) {
        DatabaseEnvelope.PayloadCase.LIST_REQUEST -> with(envelope.listRequest) {
            DatabaseMessage.ListRequest(requestId, framework.toDomain())
        }
        DatabaseEnvelope.PayloadCase.FAILED -> with(envelope.failed) { DatabaseMessage.Failed(requestId, reason) }
        DatabaseEnvelope.PayloadCase.LIST -> with(envelope.list) {
            DatabaseMessage.Databases(requestId, databasesList.map { it.toDomain() })
        }
        DatabaseEnvelope.PayloadCase.PAGE_REQUEST -> with(envelope.pageRequest) {
            DatabaseMessage.PageRequest(requestId, database, table, offset, limit, framework.toDomain())
        }
        DatabaseEnvelope.PayloadCase.PAGE -> with(envelope.page) {
            DatabaseMessage.Page(
                requestId = requestId,
                database = database,
                table = table,
                engine = engine.toDomain(),
                columns = columnsList.map { it.toDomain() },
                offset = offset,
                totalRows = totalRows,
                rows = rowsList.map { row -> row.valuesList.map { it.toDomain() } },
                shortened = shortened,
            )
        }
        DatabaseEnvelope.PayloadCase.PAYLOAD_NOT_SET, null -> Message.Unknown
    }

    private fun FrameworkDatabases.toProto(): hyunh.artemis.proto.FrameworkDatabases = frameworkDatabases {
        known = this@toProto.known
        pools += this@toProto.pools.map {
            frameworkPool {
                path = it.path
                open = it.open
                process = it.process
                pid = it.pid
            }
        }
        listedPids += this@toProto.listedPids
    }

    private fun hyunh.artemis.proto.FrameworkDatabases.toDomain() =
        FrameworkDatabases(known, poolsList.map { FrameworkPool(it.path, it.open, it.process, it.pid) }, listedPidsList)

    private fun DatabaseFile.toProto(): hyunh.artemis.proto.DatabaseFile = databaseFile {
        name = this@toProto.name
        sizeBytes = this@toProto.sizeBytes
        engine = this@toProto.engine.toProto()
        problem = this@toProto.problem.toProto()
        detail = this@toProto.detail
        tables += this@toProto.tables.map { it.toProto() }
    }

    private fun hyunh.artemis.proto.DatabaseFile.toDomain() =
        DatabaseFile(name, sizeBytes, engine.toDomain(), problem.toDomain(), detail, tablesList.map { it.toDomain() })

    private fun DatabaseTable.toProto(): hyunh.artemis.proto.DatabaseTable = databaseTable {
        name = this@toProto.name
        kind = when (this@toProto.kind) {
            TableKind.Table -> hyunh.artemis.proto.TableKind.TABLE_KIND_TABLE
            TableKind.View -> hyunh.artemis.proto.TableKind.TABLE_KIND_VIEW
            TableKind.Virtual -> hyunh.artemis.proto.TableKind.TABLE_KIND_VIRTUAL
        }
        internal = this@toProto.internal
        rowCount = this@toProto.rowCount
        columns += this@toProto.columns.map { it.toProto() }
    }

    private fun hyunh.artemis.proto.DatabaseTable.toDomain() = DatabaseTable(
        name = name,
        kind = when (kind) {
            hyunh.artemis.proto.TableKind.TABLE_KIND_VIEW -> TableKind.View
            hyunh.artemis.proto.TableKind.TABLE_KIND_VIRTUAL -> TableKind.Virtual
            // A kind added by a newer SDK is shown as a table.
            hyunh.artemis.proto.TableKind.TABLE_KIND_TABLE, hyunh.artemis.proto.TableKind.UNRECOGNIZED, null -> TableKind.Table
        },
        internal = internal,
        rowCount = rowCount,
        columns = columnsList.map { it.toDomain() },
    )

    private fun TableColumn.toProto(): hyunh.artemis.proto.TableColumn = tableColumn {
        name = this@toProto.name
        declaredType = this@toProto.declaredType
        notNull = this@toProto.notNull
        primaryKey = this@toProto.primaryKey
    }

    private fun hyunh.artemis.proto.TableColumn.toDomain() = TableColumn(name, declaredType, notNull, primaryKey)

    private fun SqlValue.toProto(): hyunh.artemis.proto.SqlValue = sqlValue {
        when (val value = this@toProto) {
            SqlValue.Null -> Unit
            is SqlValue.Integer -> integer = value.value
            is SqlValue.Real -> real = value.value
            is SqlValue.Text -> {
                text = value.value
                length = value.length
            }
            is SqlValue.Blob -> {
                blob = ByteString.copyFrom(value.bytes)
                length = value.length
            }
        }
    }

    private fun hyunh.artemis.proto.SqlValue.toDomain(): SqlValue = when (valueCase) {
        hyunh.artemis.proto.SqlValue.ValueCase.INTEGER -> SqlValue.Integer(integer)
        hyunh.artemis.proto.SqlValue.ValueCase.REAL -> SqlValue.Real(real)
        hyunh.artemis.proto.SqlValue.ValueCase.TEXT -> SqlValue.Text(text, length)
        hyunh.artemis.proto.SqlValue.ValueCase.BLOB -> SqlValue.Blob(blob.toByteArray(), length)
        hyunh.artemis.proto.SqlValue.ValueCase.VALUE_NOT_SET, null -> SqlValue.Null
    }

    private fun SqliteEngine.toProto() = when (this) {
        SqliteEngine.None -> hyunh.artemis.proto.SqliteEngine.SQLITE_ENGINE_NONE
        SqliteEngine.Framework -> hyunh.artemis.proto.SqliteEngine.SQLITE_ENGINE_FRAMEWORK
        SqliteEngine.Bundled -> hyunh.artemis.proto.SqliteEngine.SQLITE_ENGINE_BUNDLED
    }

    private fun hyunh.artemis.proto.SqliteEngine.toDomain() = when (this) {
        hyunh.artemis.proto.SqliteEngine.SQLITE_ENGINE_FRAMEWORK -> SqliteEngine.Framework
        hyunh.artemis.proto.SqliteEngine.SQLITE_ENGINE_BUNDLED -> SqliteEngine.Bundled
        hyunh.artemis.proto.SqliteEngine.SQLITE_ENGINE_NONE, hyunh.artemis.proto.SqliteEngine.UNRECOGNIZED -> SqliteEngine.None
    }

    private fun DatabaseProblem.toProto() = when (this) {
        DatabaseProblem.None -> hyunh.artemis.proto.DatabaseProblem.DATABASE_PROBLEM_NONE
        DatabaseProblem.NotSqlite -> hyunh.artemis.proto.DatabaseProblem.DATABASE_PROBLEM_NOT_SQLITE
        DatabaseProblem.OtherSqliteLibrary -> hyunh.artemis.proto.DatabaseProblem.DATABASE_PROBLEM_OTHER_SQLITE_LIBRARY
        DatabaseProblem.EngineUnknown -> hyunh.artemis.proto.DatabaseProblem.DATABASE_PROBLEM_ENGINE_UNKNOWN
        DatabaseProblem.NotOpen -> hyunh.artemis.proto.DatabaseProblem.DATABASE_PROBLEM_NOT_OPEN
        DatabaseProblem.EngineUnavailable -> hyunh.artemis.proto.DatabaseProblem.DATABASE_PROBLEM_ENGINE_UNAVAILABLE
        DatabaseProblem.ReadFailed -> hyunh.artemis.proto.DatabaseProblem.DATABASE_PROBLEM_READ_FAILED
    }

    private fun hyunh.artemis.proto.DatabaseProblem.toDomain() = when (this) {
        hyunh.artemis.proto.DatabaseProblem.DATABASE_PROBLEM_NONE -> DatabaseProblem.None
        hyunh.artemis.proto.DatabaseProblem.DATABASE_PROBLEM_NOT_SQLITE -> DatabaseProblem.NotSqlite
        hyunh.artemis.proto.DatabaseProblem.DATABASE_PROBLEM_OTHER_SQLITE_LIBRARY -> DatabaseProblem.OtherSqliteLibrary
        hyunh.artemis.proto.DatabaseProblem.DATABASE_PROBLEM_ENGINE_UNKNOWN -> DatabaseProblem.EngineUnknown
        hyunh.artemis.proto.DatabaseProblem.DATABASE_PROBLEM_NOT_OPEN -> DatabaseProblem.NotOpen
        hyunh.artemis.proto.DatabaseProblem.DATABASE_PROBLEM_ENGINE_UNAVAILABLE -> DatabaseProblem.EngineUnavailable
        // A problem added by a newer SDK is still a reason the database was not read.
        hyunh.artemis.proto.DatabaseProblem.DATABASE_PROBLEM_READ_FAILED,
        hyunh.artemis.proto.DatabaseProblem.UNRECOGNIZED,
        -> DatabaseProblem.ReadFailed
    }
}
