package hyunh.artemis.host.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString

/** A string with the colon that makes it a key, if any, or a number or literal outside a string. */
private val TOKEN = Regex(""""(?:[^"\\]|\\.)*+"(\s*:)?|-?\d[\d.eE+-]*+|\b(?:true|false|null)\b""")

private val KEY = SpanStyle(color = Color(0xFF1C4FA8))
private val STRING = SpanStyle(color = Color(0xFF17724A))
private val NUMBER = SpanStyle(color = Color(0xFFB04A00))
private val LITERAL = SpanStyle(color = Color(0xFF7446C7))

/**
 * Colors the keys and values on one [line] of formatted JSON. Each line is read on its own, so a string split over lines
 * for its length may stay uncolored; the text itself never changes.
 */
internal fun highlightJson(line: String): AnnotatedString = buildAnnotatedString {
    append(line)
    for (match in TOKEN.findAll(line)) {
        val colon = match.groups[1]
        val style = when {
            colon != null -> KEY
            match.value[0] == '"' -> STRING
            match.value[0].isLetter() -> LITERAL
            else -> NUMBER
        }
        addStyle(style, match.range.first, colon?.range?.first ?: (match.range.last + 1))
    }
}
