package hyunh.artemis.host.ui

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString

/** A string with the colon that makes it a key, if any, or a number or literal outside a string. */
private val TOKEN = Regex(""""(?:[^"\\]|\\.)*+"(\s*:)?|-?\d[\d.eE+-]*+|\b(?:true|false|null)\b""")

/** The colors of the parts of JSON. */
@Immutable
class JsonColors(val key: Color, val string: Color, val number: Color, val literal: Color)

/**
 * Colors the keys and values on one [line] of formatted JSON. Each line is read on its own, so a string split over lines
 * for its length may stay uncolored; the text itself never changes.
 */
internal fun highlightJson(line: String, colors: JsonColors): AnnotatedString = buildAnnotatedString {
    append(line)
    for (match in TOKEN.findAll(line)) {
        val colon = match.groups[1]
        val color = when {
            colon != null -> colors.key
            match.value[0] == '"' -> colors.string
            match.value[0].isLetter() -> colors.literal
            else -> colors.number
        }
        addStyle(SpanStyle(color = color), match.range.first, colon?.range?.first ?: (match.range.last + 1))
    }
}
