package hyunh.artemis.sdk.internal.layout

import kotlin.math.absoluteValue

/**
 * The source information the Compose compiler attaches to a group of the Composition, parsed. Uses no Android or
 * Compose types, so it is tested without a device.
 *
 * The compiler writes strings such as:
 * - `C(Greeting)N(name)12@340L9,13@360L20:Main.kt#abc123` — a Composable function body. `C` marks a call, `(Greeting)`
 *   is the function name, `N(…)`/`P(…)` describe parameters, then the positions of the calls made inside the body
 *   (0-based line `@` offset `L` length), then the file and the package hash
 * - `CC(Column)N(…)87@4443L61:Column.kt#2w3rfo` — an inline Composable (`CC`)
 * - `C:Main.kt#abc123` or `C89@4557L9:Column.kt#2w3rfo` — a Composable lambda (a call without a name)
 * - `122@4720L22,123@4772L66` — a control flow group (`if`, `when`): positions only, file inherited from the enclosing group
 * - `*191@7901L20,190@7788L351` — positions after `*` repeat (calls inside a loop)
 *
 * A call's own position is not in its own string. It is the next unused position of the nearest enclosing group that
 * lists positions, in call order ([Cursor]).
 *
 * The package hash is `abs(packageName.hashCode())` in base 36, which tells calls made inside Compose libraries
 * ([LibraryPackages]) from calls made in app code.
 *
 * @property isCall whether this group is a call (a Composable function body or lambda). Only calls take a position
 * @property name function name, or `null` for lambdas and non-call groups
 * @property lines 0-based lines of the calls made inside this group, in call order
 * @property repeatFrom index in [lines] where positions start repeating, or -1
 * @property file file name, or `null` when the string does not name one (it is then inherited)
 * @property packageHash package hash as written (base 36), or `null`
 */
internal class SourceInfo(
    val isCall: Boolean,
    val name: String?,
    val lines: IntArray,
    val repeatFrom: Int,
    val file: String?,
    val packageHash: String?,
) {
    companion object {
        /** Information that could not be parsed. Not a call and names nothing, so it is ignored. */
        val NONE = SourceInfo(false, null, IntArray(0), -1, null, null)

        /** Parses [text]. Never throws: anything malformed yields what could be read up to that point, or [NONE]. */
        fun parse(text: String): SourceInfo = try {
            Parser(text).parse()
        } catch (_: RuntimeException) {
            NONE
        }
    }

    private class Parser(private val text: String) {
        private var at = 0

        fun parse(): SourceInfo {
            var isCall = false
            var name: String? = null
            if (peek() == 'C') {
                isCall = true
                at++
                if (peek() == 'C') at++ // inline call
                if (peek() == '(') name = group().takeIf { it.isNotEmpty() }
            }
            // Parameter descriptions: N(…), P(…) and any other letter followed by parentheses.
            while (at + 1 < text.length && text[at].isLetter() && text[at + 1] == '(') {
                at++
                group()
            }
            val lines = ArrayList<Int>()
            var repeatFrom = -1
            var file: String? = null
            var hash: String? = null
            while (at < text.length) {
                when (val c = text[at]) {
                    ':' -> {
                        val rest = text.substring(at + 1)
                        val sharp = rest.lastIndexOf('#')
                        file = (if (sharp >= 0) rest.substring(0, sharp) else rest).takeIf { it.isNotEmpty() }
                        hash = if (sharp >= 0) rest.substring(sharp + 1).takeIf { it.isNotEmpty() } else null
                        at = text.length
                    }
                    '*' -> {
                        repeatFrom = lines.size
                        at++
                    }
                    ',' -> at++
                    else -> if (c.isDigit() || c == '@') lines += location() else return result(isCall, name, lines, repeatFrom, file, hash)
                }
            }
            return result(isCall, name, lines, repeatFrom, file, hash)
        }

        private fun result(isCall: Boolean, name: String?, lines: List<Int>, repeatFrom: Int, file: String?, hash: String?) =
            SourceInfo(isCall, name, lines.toIntArray(), if (repeatFrom in lines.indices) repeatFrom else -1, file, hash)

        /** `line@offsetLlength`. The line may be missing (-1); only the line is kept. */
        private fun location(): Int {
            val line = if (peek()?.isDigit() == true) number() else -1
            if (peek() == '@') {
                at++
                number()
                if (peek() == 'L') {
                    at++
                    number()
                }
            }
            return line
        }

        private fun number(): Int {
            val start = at
            while (at < text.length && text[at].isDigit()) at++
            require(at > start) { "number expected at $start" }
            return text.substring(start, at).toInt()
        }

        /** The content of a parenthesized group starting at [at], which ends up after the closing parenthesis. */
        private fun group(): String {
            require(peek() == '(')
            var depth = 0
            val start = at + 1
            while (at < text.length) {
                when (text[at]) {
                    '(' -> depth++
                    ')' -> if (--depth == 0) {
                        at++
                        return text.substring(start, at - 1)
                    }
                }
                at++
            }
            throw IllegalArgumentException("unclosed parenthesis")
        }

        private fun peek(): Char? = text.getOrNull(at)
    }
}

/**
 * Hands out the positions of the calls made inside one group, in call order. One per group instance in a traversal.
 */
internal class Cursor(private val info: SourceInfo) {
    private var next = 0

    /** 0-based line of the next call, or -1 if no position is left. */
    fun nextLine(): Int {
        val lines = info.lines
        if (next >= lines.size && info.repeatFrom >= 0) next = info.repeatFrom
        return if (next < lines.size) lines[next++] else -1
    }
}

/**
 * Packages of the Compose libraries. A Composable called from code in one of these packages is library-internal, and
 * the Host hides it by default.
 */
internal object LibraryPackages {
    private val names = listOf(
        "androidx.activity.compose",
        "androidx.compose.animation",
        "androidx.compose.animation.core",
        "androidx.compose.animation.graphics.vector",
        "androidx.compose.foundation",
        "androidx.compose.foundation.gestures",
        "androidx.compose.foundation.interaction",
        "androidx.compose.foundation.layout",
        "androidx.compose.foundation.lazy",
        "androidx.compose.foundation.lazy.grid",
        "androidx.compose.foundation.lazy.layout",
        "androidx.compose.foundation.lazy.staggeredgrid",
        "androidx.compose.foundation.pager",
        "androidx.compose.foundation.selection",
        "androidx.compose.foundation.text",
        "androidx.compose.foundation.text.input",
        "androidx.compose.foundation.text.input.internal",
        "androidx.compose.foundation.text.selection",
        "androidx.compose.foundation.window",
        "androidx.compose.material",
        "androidx.compose.material.internal",
        "androidx.compose.material.pullrefresh",
        "androidx.compose.material.ripple",
        "androidx.compose.material3",
        "androidx.compose.material3.adaptive",
        "androidx.compose.material3.adaptive.layout",
        "androidx.compose.material3.adaptive.navigation",
        "androidx.compose.material3.adaptive.navigationsuite",
        "androidx.compose.material3.carousel",
        "androidx.compose.material3.internal",
        "androidx.compose.material3.pulltorefresh",
        "androidx.compose.material3.windowsizeclass",
        "androidx.compose.runtime",
        "androidx.compose.runtime.livedata",
        "androidx.compose.runtime.rxjava2",
        "androidx.compose.runtime.rxjava3",
        "androidx.compose.runtime.saveable",
        "androidx.compose.ui",
        "androidx.compose.ui.graphics",
        "androidx.compose.ui.graphics.vector",
        "androidx.compose.ui.layout",
        "androidx.compose.ui.node",
        "androidx.compose.ui.platform",
        "androidx.compose.ui.text",
        "androidx.compose.ui.tooling",
        "androidx.compose.ui.viewinterop",
        "androidx.compose.ui.window",
        "androidx.lifecycle.compose",
        "androidx.navigation.compose",
    )

    private val hashes: Set<String> = names.mapTo(HashSet(), ::packageHash)

    /** Whether code in the package with [hash] belongs to a Compose library. */
    fun contains(hash: String): Boolean = hash in hashes

    /** The hash the compiler writes for [packageName]. */
    fun packageHash(packageName: String): String = packageName.hashCode().absoluteValue.toString(36)
}
