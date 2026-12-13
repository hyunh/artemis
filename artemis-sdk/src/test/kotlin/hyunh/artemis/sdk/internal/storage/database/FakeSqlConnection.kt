package hyunh.artemis.sdk.internal.storage.database

/**
 * A connection answering queries from [answer], which gets the SQL and returns rows of values (`null`, [Long],
 * [Double], [String] or [ByteArray]). Records every statement and whether it was closed.
 */
internal class FakeSqlConnection(private val answer: (String) -> List<List<Any?>>) : SqlConnection {
    val statements = mutableListOf<String>()
    var closed = false
        private set

    override fun query(sql: String, onRow: (SqlRow) -> Boolean) {
        check(!closed) { "query after close" }
        statements += sql
        for (values in answer(sql)) if (!onRow(Row(values))) break
    }

    override fun close() {
        closed = true
    }

    private class Row(private val values: List<Any?>) : SqlRow {
        override val columnCount get() = values.size

        override fun type(column: Int) = when (values[column]) {
            null -> SqlType.Null
            is Long -> SqlType.Integer
            is Double -> SqlType.Real
            is String -> SqlType.Text
            is ByteArray -> SqlType.Blob
            else -> error("unsupported value ${values[column]}")
        }

        override fun long(column: Int) = values[column] as Long

        override fun double(column: Int) = values[column] as Double

        override fun text(column: Int) = values[column] as String

        override fun blob(column: Int) = values[column] as ByteArray
    }
}
