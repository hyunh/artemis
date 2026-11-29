package hyunh.artemis.host.network

/** [formatJson]의 결과. */
sealed interface JsonFormat {
    data class Formatted(val text: String) : JsonFormat

    /** 문법에 맞게 시작했지만 끝나기 전에 입력이 끝났다. [text]는 거기까지 정렬한 것이다. */
    data class Incomplete(val text: String) : JsonFormat

    data object Invalid : JsonFormat

    /** 중첩이 너무 깊거나 정렬한 결과가 너무 커서 정렬하지 않는다. */
    data object TooComplex : JsonFormat
}

private const val MAX_DEPTH = 100
private const val MAX_OUTPUT_LENGTH = 8 * 1024 * 1024

private val NUMBER = Regex("""-?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?""")

private enum class Expect { Value, ValueOrEnd, Key, KeyOrEnd, Colon, CommaOrEnd, End }

/**
 * JSON의 들여쓰기를 다시 한다. 공백 밖의 글자는 바꾸지 않으므로 숫자 표기, 키 순서, 중복 키가 원문
 * 그대로 남는다. 손상된 입력이 와도 스택이 넘치지 않도록 재귀를 쓰지 않는다.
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
        // 배열의 첫 원소와 객체의 첫 키 앞에서 줄을 바꾼다. 빈 배열·객체는 한 줄로 남는다.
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

/** 리터럴이나 숫자가 중간에 끊긴 것일 수 있는지. */
private fun isTokenPrefix(token: String): Boolean = token.isNotEmpty() &&
    (listOf("true", "false", "null").any { it.startsWith(token) } || token == "-" || NUMBER.matches("${token}0"))

private const val INVALID = -1
private const val UNTERMINATED = -2

/** [start]의 따옴표로 시작하는 문자열이 끝난 다음 위치. */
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
