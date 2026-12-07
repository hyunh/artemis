package hyunh.artemis.host.network

/** The result of [formatJson]. */
sealed interface JsonFormat {
    data class Formatted(val text: String) : JsonFormat

    /** Started validly, but the input ended before the JSON did. [text] is formatted up to that point. */
    data class Incomplete(val text: String) : JsonFormat

    data object Invalid : JsonFormat

    /** Not formatted because nesting is too deep or the formatted result is too large. */
    data object TooComplex : JsonFormat
}

private const val MAX_DEPTH = 100
private const val MAX_OUTPUT_LENGTH = 8 * 1024 * 1024

private val NUMBER = Regex("""-?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?""")

private enum class Expect { Value, ValueOrEnd, Key, KeyOrEnd, Colon, CommaOrEnd, End }

/**
 * Re-indents JSON. Nothing but whitespace is changed, so number notation, key order and duplicate keys stay as in the
 * original. No recursion is used, so corrupt input cannot overflow the stack.
 */
fun formatJson(input: String): JsonFormat {
    val out = StringBuilder()
    val open = ArrayDeque<Char>()
    var expect = Expect.Value
    var index = 0

    fun newLine() {
        out.append('\n')
        repeat(open.size) { out.append("  ") }
    }

    fun afterValue() = if (open.isEmpty()) Expect.End else Expect.CommaOrEnd

    while (true) {
        while (index < input.length && input[index] in " \t\r\n") index++
        if (out.length > MAX_OUTPUT_LENGTH) return JsonFormat.TooComplex
        if (index == input.length) break

        val char = input[index]
        val valueExpected = expect == Expect.Value || expect == Expect.ValueOrEnd
        val keyExpected = expect == Expect.Key || expect == Expect.KeyOrEnd
        // Break the line before the first element of an array and the first key of an object. Empty ones stay on one
        // line.
        if ((expect == Expect.ValueOrEnd && char != ']') || (expect == Expect.KeyOrEnd && char != '}')) newLine()

        when {
            (char == '{' || char == '[') && valueExpected -> {
                if (open.size == MAX_DEPTH) return JsonFormat.TooComplex
                out.append(char)
                open.addLast(char)
                expect = if (char == '{') Expect.KeyOrEnd else Expect.ValueOrEnd
                index++
            }
            char == '}' || char == ']' -> {
                val opening = if (char == '}') '{' else '['
                val empty = expect == if (char == '}') Expect.KeyOrEnd else Expect.ValueOrEnd
                if (open.lastOrNull() != opening || !(empty || expect == Expect.CommaOrEnd)) return JsonFormat.Invalid
                open.removeLast()
                if (!empty) newLine()
                out.append(char)
                expect = afterValue()
                index++
            }
            char == ',' && expect == Expect.CommaOrEnd -> {
                out.append(char)
                newLine()
                expect = if (open.last() == '{') Expect.Key else Expect.Value
                index++
            }
            char == ':' && expect == Expect.Colon -> {
                out.append(": ")
                expect = Expect.Value
                index++
            }
            char == '"' && (valueExpected || keyExpected) -> {
                val end = scanString(input, index)
                if (end == INVALID) return JsonFormat.Invalid
                if (end == UNTERMINATED) {
                    out.append(input, index, input.length)
                    return JsonFormat.Incomplete(out.toString())
                }
                out.append(input, index, end)
                expect = if (keyExpected) Expect.Colon else afterValue()
                index = end
            }
            valueExpected -> {
                var end = index
                while (end < input.length && input[end] !in " \t\r\n,:[]{}\"") end++
                val token = input.substring(index, end)
                if (token != "true" && token != "false" && token != "null" && !NUMBER.matches(token)) {
                    if (end < input.length || !isTokenPrefix(token)) return JsonFormat.Invalid
                    out.append(token)
                    return JsonFormat.Incomplete(out.toString())
                }
                out.append(token)
                expect = afterValue()
                index = end
            }
            else -> return JsonFormat.Invalid
        }
    }
    return if (expect == Expect.End) JsonFormat.Formatted(out.toString()) else JsonFormat.Incomplete(out.toString())
}

/** Whether this could be a literal or number cut off midway. */
private fun isTokenPrefix(token: String): Boolean = token.isNotEmpty() &&
    (listOf("true", "false", "null").any { it.startsWith(token) } || token == "-" || NUMBER.matches("${token}0"))

private const val INVALID = -1
private const val UNTERMINATED = -2

/** The position right after the string that starts with the quote at [start]. */
private fun scanString(input: String, start: Int): Int {
    var index = start + 1
    while (index < input.length) {
        val char = input[index]
        when {
            char == '"' -> return index + 1
            char < ' ' -> return INVALID
            char == '\\' -> {
                val escaped = input.getOrNull(index + 1) ?: return UNTERMINATED
                if (escaped == 'u') {
                    for (offset in 2..5) {
                        val hex = input.getOrNull(index + offset) ?: return UNTERMINATED
                        if (hex.digitToIntOrNull(16) == null) return INVALID
                    }
                    index += 6
                } else {
                    if (escaped !in "\"\\/bfnrt") return INVALID
                    index += 2
                }
            }
            else -> index++
        }
    }
    return UNTERMINATED
}
