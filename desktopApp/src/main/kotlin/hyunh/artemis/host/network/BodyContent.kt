package hyunh.artemis.host.network

import hyunh.artemis.core.HttpHeader
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** How a body is shown on screen. */
sealed interface BodyContent {
    /** There is no body. */
    data object None : BodyContent

    /** A zero-length body. */
    data object Empty : BodyContent

    /** There is a body, but the SDK sent none of its content. */
    data object NotCaptured : BodyContent

    /** A binary format such as an image, so the SDK deliberately sent only the size without content. */
    data class SizeOnly(val mimeType: String) : BodyContent

    /** Discarded because of the Host's memory limit. */
    data object Discarded : BodyContent

    data class Text(val text: String, val kind: TextKind) : BodyContent

    /** Not text, so the content is not shown. */
    data class Binary(val mimeType: String?) : BodyContent
}

enum class TextKind {
    Plain,

    /** Formatted JSON. For a truncated body, up to the part received. */
    Json,

    /** Should be JSON but is not valid, so shown as the original text. */
    InvalidJson,

    /** JSON, but too complex, so shown as the original text. */
    UnformattedJson,
}

/** The MIME type (lowercase) of the `Content-Type` header. `null` if absent or masked. */
fun mimeType(headers: List<HttpHeader>): String? =
    contentType(headers)?.substringBefore(';')?.trim()?.lowercase()?.takeIf { '/' in it }

private fun contentType(headers: List<HttpHeader>): String? =
    headers.firstOrNull { !it.masked && it.name.equals("Content-Type", ignoreCase = true) }?.value

/** Decides what to show from a body and the headers of the side it belongs to. */
fun bodyContent(body: CapturedBody?, headers: List<HttpHeader>): BodyContent {
    if (body == null) return BodyContent.None
    val data = body.data ?: return BodyContent.Discarded
    val mime = mimeType(headers)
    if (data.isEmpty()) {
        return when {
            !body.truncated -> BodyContent.Empty
            // The SDK sends only the size of a binary body, without its content. Tell this apart from not capturing it
            // and say why.
            mime != null && isBinaryType(mime) -> BodyContent.SizeOnly(mime)
            else -> BodyContent.NotCaptured
        }
    }

    val text = originalText(body, headers) ?: return BodyContent.Binary(mime)

    val declaredJson = mime != null && (mime.substringAfter('/') == "json" || mime.endsWith("+json"))
    val looksJson = text.trimStart().let { it.startsWith('{') || it.startsWith('[') }
    if (!declaredJson && !looksJson) return BodyContent.Text(text, TextKind.Plain)

    return when (val format = formatJson(text)) {
        is JsonFormat.Formatted -> BodyContent.Text(format.text, TextKind.Json)
        // Truncated JSON is expected to have no end.
        is JsonFormat.Incomplete ->
            if (body.truncated) BodyContent.Text(format.text, TextKind.Json) else notJson(text, declaredJson)
        JsonFormat.Invalid -> notJson(text, declaredJson)
        JsonFormat.TooComplex -> BodyContent.Text(text, TextKind.UnformattedJson)
    }
}

/**
 * The received body decoded as text, before any formatting: what [bodyContent] shows as [BodyContent.Text], or `null`
 * when there is no such text (no body, zero bytes, content not received or dropped, or not text).
 */
fun originalText(body: CapturedBody?, headers: List<HttpHeader>): String? {
    val data = body?.data?.takeIf { it.isNotEmpty() } ?: return null
    val mime = mimeType(headers)
    if (mime != null && isBinaryType(mime)) return null
    // Even if Content-Type says text, the content may be garbled (e.g. still compressed), so check the actual bytes.
    return decodeText(data, charsetOf(headers), body.truncated)
}

/** A body not declared as JSON that happens to start with a bracket is not an error. */
private fun notJson(text: String, declaredJson: Boolean) =
    BodyContent.Text(text, if (declaredJson) TextKind.InvalidJson else TextKind.Plain)

private fun isBinaryType(mime: String): Boolean {
    if (mime.endsWith("+xml") || mime.endsWith("+json")) return false
    val type = mime.substringBefore('/')
    return type in BINARY_TOP_LEVEL_TYPES || mime in BINARY_TYPES || mime.endsWith("+zip")
}

/** Kept in line with the formats for which the SDK sends only the size without content. */
private val BINARY_TOP_LEVEL_TYPES = setOf("image", "audio", "video", "font", "multipart")

private val BINARY_TYPES = setOf(
    "application/octet-stream",
    "application/pdf",
    "application/zip",
    "application/gzip",
    "application/protobuf",
    "application/x-protobuf",
    "application/vnd.google.protobuf",
    "application/wasm",
    "application/vnd.android.package-archive",
)

private fun charsetOf(headers: List<HttpHeader>): Charset {
    val name = contentType(headers)
        ?.split(';')
        ?.map { it.trim() }
        ?.firstOrNull { it.startsWith("charset=", ignoreCase = true) }
        ?.substringAfter('=')
        ?.trim('"', ' ')
    return try {
        name?.let(Charset::forName) ?: Charsets.UTF_8
    } catch (_: IllegalArgumentException) {
        Charsets.UTF_8
    }
}

/** `null` if it cannot be decoded as text. */
private fun decodeText(data: ByteArray, charset: Charset, truncated: Boolean): String? {
    val decoder = charset.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    val out = CharBuffer.allocate((data.size * decoder.maxCharsPerByte().toDouble()).toInt() + 1)
    // A truncated body may end in the middle of a character. Tell the decoder more input follows so it is not an error.
    val result = decoder.decode(ByteBuffer.wrap(data), out, !truncated)
    if (result.isError) return null
    out.flip()
    val text = out.toString().removePrefix("﻿")

    var controls = 0
    for (char in text) {
        if (char == '\u0000') return null
        if (char.isISOControl() && char !in "\t\n\r\u000C") controls++
    }
    return if (controls * 20 > text.length) null else text
}

/**
 * The lines to draw on screen separately. Long lines are split every [maxLength] characters. Drawing a large body as
 * one chunk freezes the screen.
 */
fun displayLines(text: String, maxLength: Int = 2_000): List<String> = buildList {
    text.lineSequence().forEach { line ->
        var start = 0
        while (line.length - start > maxLength) {
            var end = start + maxLength
            // Do not split the two halves of a surrogate pair.
            if (line[end - 1].isHighSurrogate()) end--
            add(line.substring(start, end))
            start = end
        }
        add(line.substring(start))
    }
}
