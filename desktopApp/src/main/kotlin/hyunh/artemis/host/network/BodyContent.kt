package hyunh.artemis.host.network

import hyunh.artemis.core.HttpHeader
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** 바디를 화면에 어떻게 보일지. */
sealed interface BodyContent {
    /** 바디가 없다. */
    data object None : BodyContent

    /** 길이 0인 바디. */
    data object Empty : BodyContent

    /** 바디는 있지만 SDK가 내용을 하나도 보내지 않았다. */
    data object NotCaptured : BodyContent

    /** 이미지 같은 바이너리 형식이라 SDK가 일부러 내용 없이 크기만 보냈다. */
    data class SizeOnly(val mimeType: String) : BodyContent

    /** Host의 메모리 상한 때문에 버렸다. */
    data object Discarded : BodyContent

    data class Text(val text: String, val kind: TextKind) : BodyContent

    /** 텍스트가 아니어서 내용을 보여주지 않는다. */
    data class Binary(val mimeType: String?) : BodyContent
}

enum class TextKind {
    Plain,

    /** 정렬한 JSON. 잘린 바디면 받은 부분까지다. */
    Json,

    /** JSON이어야 하는데 문법에 맞지 않아 원문 그대로다. */
    InvalidJson,

    /** JSON이지만 너무 복잡해 원문 그대로다. */
    UnformattedJson,
}

/** `Content-Type` 헤더의 MIME 타입(소문자). 없거나 가려졌으면 `null`. */
fun mimeType(headers: List<HttpHeader>): String? =
    contentType(headers)?.substringBefore(';')?.trim()?.lowercase()?.takeIf { '/' in it }

private fun contentType(headers: List<HttpHeader>): String? =
    headers.firstOrNull { !it.masked && it.name.equals("Content-Type", ignoreCase = true) }?.value

/** 바디와 그 바디가 속한 쪽의 헤더로 보일 내용을 정한다. */
fun bodyContent(body: CapturedBody?, headers: List<HttpHeader>): BodyContent {
    if (body == null) return BodyContent.None
    val data = body.data ?: return BodyContent.Discarded
    val mime = mimeType(headers)
    if (data.isEmpty()) {
        return when {
            !body.truncated -> BodyContent.Empty
            // SDK는 바이너리 형식의 바디를 담지 않고 크기만 보낸다. 받지 못한 것과 구분해 이유를 알린다.
            mime != null && isBinaryType(mime) -> BodyContent.SizeOnly(mime)
            else -> BodyContent.NotCaptured
        }
    }

    if (mime != null && isBinaryType(mime)) return BodyContent.Binary(mime)
    // Content-Type이 텍스트여도 압축된 채로 오는 등 내용이 깨져 있을 수 있어 실제 바이트를 확인한다.
    val text = decodeText(data, charsetOf(headers), body.truncated) ?: return BodyContent.Binary(mime)

    val declaredJson = mime != null && (mime.substringAfter('/') == "json" || mime.endsWith("+json"))
    val looksJson = text.trimStart().let { it.startsWith('{') || it.startsWith('[') }
    if (!declaredJson && !looksJson) return BodyContent.Text(text, TextKind.Plain)

    return when (val format = formatJson(text)) {
        is JsonFormat.Formatted -> BodyContent.Text(format.text, TextKind.Json)
        // 잘린 JSON은 끝이 없는 것이 정상이다.
        is JsonFormat.Incomplete ->
            if (body.truncated) BodyContent.Text(format.text, TextKind.Json) else notJson(text, declaredJson)
        JsonFormat.Invalid -> notJson(text, declaredJson)
        JsonFormat.TooComplex -> BodyContent.Text(text, TextKind.UnformattedJson)
    }
}

/** JSON이라고 알리지 않은 바디가 우연히 괄호로 시작하는 것은 오류가 아니다. */
private fun notJson(text: String, declaredJson: Boolean) =
    BodyContent.Text(text, if (declaredJson) TextKind.InvalidJson else TextKind.Plain)

private fun isBinaryType(mime: String): Boolean {
    if (mime.endsWith("+xml") || mime.endsWith("+json")) return false
    val type = mime.substringBefore('/')
    return type in BINARY_TOP_LEVEL_TYPES || mime in BINARY_TYPES || mime.endsWith("+zip")
}

/** SDK가 내용 없이 크기만 보내는 형식과 맞춘다. */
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

/** 텍스트로 해석할 수 없으면 `null`. */
private fun decodeText(data: ByteArray, charset: Charset, truncated: Boolean): String? {
    val decoder = charset.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT)
        .onUnmappableCharacter(CodingErrorAction.REPORT)
    val out = CharBuffer.allocate((data.size * decoder.maxCharsPerByte().toDouble()).toInt() + 1)
    // 잘린 바디는 마지막 글자가 중간에서 끊길 수 있다. 입력이 더 있다고 알려 오류로 보지 않게 한다.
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
 * 화면에 나눠 그릴 줄 목록. 긴 줄은 [maxLength]자 단위로 나눈다. 한 덩어리로 그리면 큰 바디에서 화면이
 * 멈춘다.
 */
fun displayLines(text: String, maxLength: Int = 2_000): List<String> = buildList {
    text.lineSequence().forEach { line ->
        var start = 0
        while (line.length - start > maxLength) {
            var end = start + maxLength
            // 보조 문자의 두 조각은 갈라놓지 않는다.
            if (line[end - 1].isHighSurrogate()) end--
            add(line.substring(start, end))
            start = end
        }
        add(line.substring(start))
    }
}
