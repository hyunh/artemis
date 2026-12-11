package hyunh.artemis.sdk.internal

import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.HttpHeader
import hyunh.artemis.core.Message
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSink
import okio.BufferedSource
import okio.ForwardingSource
import okio.Sink
import okio.Source
import okio.Timeout
import okio.buffer
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Observes one HTTP request and turns it into events.
 *
 * The app's requests, responses and exceptions are not changed. Masking and the body limit apply only to the copy sent
 * to the Host. A capture failure ends with that event being dropped.
 *
 * One request is two events: [Message.NetworkRequest] when sent, and [Message.NetworkResponse] or
 * [Message.NetworkFailure] when it ends. A response is considered finished when the app has read its body to the end
 * or closed it.
 */
internal object NetworkCapture {
    /**
     * Maximum bytes captured from one body. Truncated here even if the configured limit is larger. Without this cap, a
     * large configured value could exceed the frame limit and drop the session.
     */
    const val MAX_CAPTURED_BODY_BYTES: Long = 4L * 1024 * 1024

    fun intercept(chain: Interceptor.Chain, collector: EventCollector, settings: SettingsStore): Response {
        val original = chain.request()
        // null when not connected or turned off; the request is left untouched.
        val exchange = quietly { begin(original, collector, settings) } ?: return chain.proceed(original)
        val response = try {
            chain.proceed(exchange.outgoing)
        } catch (t: Throwable) {
            quietly { exchange.fail(describe(t)) }
            throw t
        }
        // If the response could not be wrapped, return the original response, but finish without a body so the Host row
        // does not stay in progress.
        return quietly { observe(response, exchange, settings.current) }
            ?: response.also { quietly { exchange.respond(response.code, emptyList(), body = null) } }
    }

    /**
     * Creates the [Exchange] that observes a request. `null` when not capturing.
     *
     * With no body, or a body that is not captured, the request event is sent right away. A captured body wraps the
     * app's body, copies the bytes passing through as OkHttp actually sends it, and sends the request event once it is
     * fully written. The app's `writeTo` is not called separately, so a one-shot body is still written only once.
     */
    private fun begin(request: Request, collector: EventCollector, store: SettingsStore): Exchange? {
        val sink = collector.current ?: return null
        val settings = store.current
        if (!settings.network) return null

        val id = collector.newRequestId()
        val startTimeMs = System.currentTimeMillis()
        val body = request.body
        val declaredSize = body?.let { quietly { it.contentLength() } } ?: HttpBody.UNKNOWN_SIZE
        val headers = requestHeaders(request, declaredSize).toEvent(settings)
        val exchange = Exchange(sink, id, System.nanoTime()) { captured ->
            Message.NetworkRequest(id, startTimeMs, request.method, request.url.toString(), headers, captured)
        }

        if (body == null) {
            exchange.sendRequest(null)
            return exchange.also { it.outgoing = request }
        }
        val notCopied = HttpBody(ByteArray(0), declaredSize, truncated = declaredSize != 0L)
        val limit = captureLimit(settings, quietly { body.contentType() }?.toString())
        if (declaredSize == 0L || limit == 0L || quietly { body.isDuplex() } != false) {
            exchange.sendRequest(if (declaredSize == 0L) HttpBody(ByteArray(0), 0, truncated = false) else notCopied)
            return exchange.also { it.outgoing = request }
        }

        val tee = TeeRequestBody(body, BodyCopy(limit, declaredSize), declaredSize, onWritten = exchange::sendRequest)
        exchange.pendingRequestBody = tee::captured
        exchange.outgoing = request.newBuilder().method(request.method, tee).build()
        return exchange
    }

    /**
     * Adds to the app's headers the `Content-Type` and `Content-Length` that OkHttp derives from the body and adds after
     * the interceptor. Without them the Host cannot tell the body's format.
     */
    private fun requestHeaders(request: Request, declaredSize: Long): List<Pair<String, String>> {
        val headers = request.headers.toPairs().toMutableList()
        val body = request.body ?: return headers

        fun set(name: String, value: String) {
            headers.removeAll { it.first.equals(name, ignoreCase = true) }
            headers += name to value
        }
        quietly { body.contentType() }?.let { set("Content-Type", it.toString()) }
        if (declaredSize >= 0) set("Content-Length", declaredSize.toString())
        return headers
    }

    /** On receiving a response. If it has a body, returns a response that copies the bytes the app reads on the side. */
    private fun observe(response: Response, exchange: Exchange, settings: Settings): Response {
        val status = response.code
        val headers = response.headers.toPairs().toEvent(settings)
        val body: ResponseBody? = response.body

        // The app may never close a response without a body, so finish right away. After 101 the stream is no longer HTTP,
        // so the body is not wrapped.
        if (body == null || status == 101 || status == 204 || status == 304 || response.request.method == "HEAD") {
            exchange.respond(status, headers, body = null)
            return response
        }
        val declaredSize = body.contentLength()
        if (declaredSize == 0L) {
            exchange.respond(status, headers, HttpBody(ByteArray(0), 0, truncated = false))
            return response
        }

        val contentType = quietly { body.contentType() }?.toString() ?: response.header("Content-Type")
        val source = TeeSource(
            delegate = body.source(),
            copy = BodyCopy(captureLimit(settings, contentType), declaredSize),
            declaredSize = declaredSize,
            onEnd = { exchange.respond(status, headers, it) },
            onError = { exchange.fail("HTTP $status, while receiving the body: ${describe(it)}") },
        )
        return response.newBuilder().body(TeeResponseBody(body, source.buffer())).build()
    }

    /**
     * Number of bytes to capture from one body. Bodies the Host cannot display, such as images, video and audio, are not
     * captured; only their size is sent. Such bodies are large, and capturing them would only make large copies on the
     * app thread for no gain.
     */
    private fun captureLimit(settings: Settings, contentType: String?): Long =
        if (isBinary(contentType)) 0L else minOf(settings.maxBodyBytes, MAX_CAPTURED_BODY_BYTES)

    private fun isBinary(contentType: String?): Boolean {
        val mediaType = contentType?.substringBefore(';')?.trim()?.lowercase() ?: return false
        val (type, subtype) = mediaType.split('/', limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        return type in BINARY_TYPES || mediaType in BINARY_MEDIA_TYPES || subtype.endsWith("+zip")
    }

    private val BINARY_TYPES = setOf("image", "audio", "video", "font", "multipart")
    private val BINARY_MEDIA_TYPES = setOf(
        "application/octet-stream", "application/pdf", "application/zip", "application/gzip",
        "application/x-protobuf", "application/protobuf", "application/vnd.google.protobuf", "application/wasm",
    )

    private fun Headers.toPairs(): List<Pair<String, String>> = List(size) { name(it) to value(it) }

    private fun List<Pair<String, String>>.toEvent(settings: Settings): List<HttpHeader> = map { (name, value) ->
        if (settings.isMasked(name)) HttpHeader(name, Settings.MASKED_VALUE, masked = true) else HttpHeader(name, value)
    }

    private fun describe(error: Throwable): String {
        val type = error.javaClass.simpleName.ifEmpty { error.javaClass.name }
        return error.message?.let { "$type: $it" } ?: type
    }
}

/**
 * The events of one request. Sends the request event and the end event once each, request event first.
 *
 * If it ends before the request body is fully written (connection failure, etc.), the request event is sent first,
 * carrying the body copied so far marked as truncated.
 */
private class Exchange(
    private val sink: EventSink,
    val id: Long,
    private val startNanos: Long,
    private val requestEvent: (HttpBody?) -> Message.NetworkRequest,
) {
    private val requestSent = AtomicBoolean(false)
    private val finished = AtomicBoolean(false)

    /** The request handed to OkHttp. It may be wrapped to copy the body. */
    lateinit var outgoing: Request

    /** The body to include if it ends before the request body is fully written. */
    var pendingRequestBody: () -> HttpBody? = { null }

    fun sendRequest(body: HttpBody?) {
        if (requestSent.compareAndSet(false, true)) sink.offer(requestEvent(body))
    }

    fun respond(status: Int, headers: List<HttpHeader>, body: HttpBody?) {
        if (finished.compareAndSet(false, true)) {
            sendRequest(pendingRequestBody())
            sink.offer(Message.NetworkResponse(id, status, headers, body, elapsedMs()))
        }
    }

    fun fail(reason: String) {
        if (finished.compareAndSet(false, true)) {
            sendRequest(pendingRequestBody())
            sink.offer(Message.NetworkFailure(id, reason, elapsedMs()))
        }
    }

    private fun elapsedMs(): Long = (System.nanoTime() - startNanos) / 1_000_000
}

/**
 * Copies the first [limit] bytes passing through and counts the total size.
 *
 * When the size is known, bytes go straight into a single array of that size; only when unknown does it grow by
 * doubling. If the filled array fits exactly, it is handed out without copying. This avoids making several copies of
 * a large body on the app thread.
 */
private class BodyCopy(private val limit: Long, declaredSize: Long) {
    private var bytes = ByteArray(
        if (declaredSize in 0..limit) declaredSize.toInt() else minOf(limit, INITIAL_CAPACITY.toLong()).toInt(),
    )
    private var length = 0

    var size = 0L
        private set

    val overflowed: Boolean get() = size > limit

    // Copies bytes instead of sharing segments. Sharing small pieces would pin an 8KB buffer for each piece.
    private val into = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            System.arraycopy(b, off, bytes, length, len)
            length += len
        }
    }

    /** Looks at [byteCount] bytes of [source] from [offset]. Does not consume [source]. */
    fun add(source: Buffer, offset: Long, byteCount: Long) {
        size += byteCount
        val take = minOf(byteCount, limit - length)
        if (take <= 0) return
        ensureCapacity(length + take.toInt())
        source.copyTo(into, offset, take)
    }

    /** Starts capturing over. Used when the same body is written again (retry). */
    fun reset() {
        length = 0
        size = 0
    }

    fun toByteArray(): ByteArray = if (length == bytes.size) bytes else bytes.copyOf(length)

    private fun ensureCapacity(needed: Int) {
        if (needed <= bytes.size) return
        bytes = bytes.copyOf(minOf(limit, maxOf(needed.toLong(), bytes.size * 2L)).toInt())
    }

    private companion object {
        const val INITIAL_CAPACITY = 8 * 1024
    }
}

/**
 * Wraps the app's request body and captures into [copy] the bytes passing through as OkHttp sends it. Calls
 * [onWritten] once when fully written. Size, format and one-shot-ness follow the original body.
 */
private class TeeRequestBody(
    private val delegate: RequestBody,
    private val copy: BodyCopy,
    private val declaredSize: Long,
    private val onWritten: (HttpBody) -> Unit,
) : RequestBody() {
    @Volatile private var written = false

    override fun contentType() = delegate.contentType()

    override fun contentLength() = delegate.contentLength()

    override fun isOneShot() = delegate.isOneShot()

    override fun isDuplex() = delegate.isDuplex()

    override fun writeTo(sink: BufferedSink) {
        // When written again for a retry or redirect, pass it straight through if already captured.
        if (written) return delegate.writeTo(sink)
        synchronized(copy) { copy.reset() }
        val tee = CopyingSink(sink, copy).buffer()
        delegate.writeTo(tee)
        tee.emit()
        written = true
        quietly { onWritten(captured()) }
    }

    /** The body captured so far. Marked truncated if not fully written. */
    fun captured(): HttpBody = synchronized(copy) {
        val data = copy.toByteArray()
        val complete = written && !copy.overflowed
        HttpBody(data, if (complete) data.size.toLong() else declaredSize, truncated = !complete)
    }
}

/** Passes written bytes to [downstream] while capturing them into [copy]. Writing continues even if capturing fails. */
private class CopyingSink(private val downstream: Sink, private val copy: BodyCopy) : Sink {
    override fun write(source: Buffer, byteCount: Long) {
        quietly { synchronized(copy) { copy.add(source, 0, byteCount) } }
        downstream.write(source, byteCount)
    }

    override fun flush() = downstream.flush()

    override fun timeout(): Timeout = downstream.timeout()

    // Even if the original body closes the sink, OkHttp closes its own sink. Only flush what was written.
    override fun close() = Unit
}

/**
 * Passes the bytes the app reads through unchanged while making a copy. Nothing is read ahead, so the app receives
 * bytes at the same time as before.
 *
 * Calls [onEnd] when read to the end or closed, or [onError] when reading fails. Only one of them is called, once.
 */
private class TeeSource(
    delegate: Source,
    copy: BodyCopy,
    private val declaredSize: Long,
    private val onEnd: (HttpBody) -> Unit,
    private val onError: (Throwable) -> Unit,
) : ForwardingSource(delegate) {
    /** `null` once the end event has been sent. */
    private var copy: BodyCopy? = copy

    override fun read(sink: Buffer, byteCount: Long): Long {
        val count = try {
            super.read(sink, byteCount)
        } catch (t: Throwable) {
            quietly { takeCopy()?.let { onError(t) } }
            throw t
        }
        quietly {
            if (count == -1L) end(exhausted = true) else synchronized(this) { copy?.add(sink, sink.size - count, count) }
        }
        return count
    }

    override fun close() {
        quietly { end(exhausted = false) }
        super.close()
    }

    private fun end(exhausted: Boolean) {
        val copy = takeCopy() ?: return
        val data = copy.toByteArray()
        // If closed before being fully read, the only known original size is the one the response declared. Without it,
        // the size is unknown.
        val totalSize = when {
            exhausted -> copy.size
            declaredSize >= 0 -> declaredSize
            else -> HttpBody.UNKNOWN_SIZE
        }
        val truncated = totalSize == HttpBody.UNKNOWN_SIZE || data.size < totalSize
        onEnd(HttpBody(data, totalSize, truncated))
    }

    private fun takeCopy(): BodyCopy? = synchronized(this) { copy.also { copy = null } }
}

private class TeeResponseBody(
    private val delegate: ResponseBody,
    private val source: BufferedSource,
) : ResponseBody() {
    override fun contentType() = delegate.contentType()

    override fun contentLength() = delegate.contentLength()

    override fun source() = source
}

/** Keeps any failure on the capture path from reaching the app. `null` on failure. */
private inline fun <T> quietly(block: () -> T): T? = try {
    block()
} catch (t: Throwable) {
    runCatching { AndroidLog.warn("Failed to capture a network event", t) }
    null
}
