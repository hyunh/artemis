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
 * HTTP 요청 하나를 관찰해 이벤트로 만든다.
 *
 * 앱의 요청·응답·예외는 바꾸지 않는다. 마스킹과 바디 상한은 Host로 보내는 사본에만 적용한다. 수집하다
 * 실패하면 그 이벤트를 버리는 것으로 끝낸다.
 *
 * 요청 하나는 이벤트 둘이다. 보낼 때 [Message.NetworkRequest], 끝날 때 [Message.NetworkResponse] 또는
 * [Message.NetworkFailure]다. 응답은 앱이 바디를 끝까지 읽었거나 닫은 때 끝난 것으로 본다.
 */
internal object NetworkCapture {
    /**
     * 바디 하나에서 담는 최대 바이트. 설정한 상한이 더 커도 여기서 자른다. 이 제한이 없으면 큰 설정값이
     * 프레임 상한을 넘겨 세션이 끊길 수 있다.
     */
    const val MAX_CAPTURED_BODY_BYTES: Long = 4L * 1024 * 1024

    fun intercept(chain: Interceptor.Chain, collector: EventCollector, settings: SettingsStore): Response {
        val original = chain.request()
        // 연결되지 않았거나 꺼져 있으면 null이고, 요청에는 손대지 않는다.
        val exchange = quietly { begin(original, collector, settings) } ?: return chain.proceed(original)
        val response = try {
            chain.proceed(exchange.outgoing)
        } catch (t: Throwable) {
            quietly { exchange.fail(describe(t)) }
            throw t
        }
        // 응답을 감싸지 못했으면 원래 응답을 돌려주되, Host의 행이 진행 중으로 남지 않게 바디 없이 끝낸다.
        return quietly { observe(response, exchange, settings.current) }
            ?: response.also { quietly { exchange.respond(response.code, emptyList(), body = null) } }
    }

    /**
     * 요청을 관찰할 [Exchange]를 만든다. 수집하지 않으면 `null`.
     *
     * 바디가 없거나 담지 않는 바디면 요청 이벤트를 바로 보낸다. 담는 바디는 앱의 바디를 감싸, OkHttp가 실제로
     * 보낼 때 지나가는 바이트를 복사하고 다 쓴 뒤 요청 이벤트를 보낸다. 앱의 `writeTo`를 따로 부르지 않으므로
     * 한 번만 쓸 수 있는 바디도 원래대로 한 번만 쓰인다.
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
     * 앱이 넣은 헤더에, OkHttp가 바디를 보고 인터셉터 뒤에서 붙이는 `Content-Type`·`Content-Length`를 더한다.
     * 이 둘이 없으면 Host가 바디의 형식을 알 수 없다.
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

    /** 응답을 받았을 때. 바디가 있으면 앱이 읽는 바이트를 옆에서 복사하는 응답으로 바꿔 돌려준다. */
    private fun observe(response: Response, exchange: Exchange, settings: Settings): Response {
        val status = response.code
        val headers = response.headers.toPairs().toEvent(settings)
        val body: ResponseBody? = response.body

        // 바디가 없는 응답은 앱이 닫지 않을 수 있어 바로 끝낸다. 101은 이후가 HTTP가 아니므로 바디를 감싸지 않는다.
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
            onError = { exchange.fail("HTTP $status 본문 수신 중 ${describe(it)}") },
        )
        return response.newBuilder().body(TeeResponseBody(body, source.buffer())).build()
    }

    /**
     * 바디 하나에서 담을 바이트 수. 이미지·영상·오디오처럼 Host가 내용을 보여줄 수 없는 바디는 담지 않고 크기만
     * 보낸다. 이런 바디는 크기가 커서, 담으면 앱 스레드에서 큰 사본을 만들 뿐 얻는 것이 없다.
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
 * 요청 하나의 이벤트. 요청 이벤트와 끝 이벤트를 각각 한 번만, 요청 이벤트를 먼저 보낸다.
 *
 * 요청 바디를 다 쓰기 전에 끝나면(연결 실패 등) 그때까지 복사한 바디를 잘린 것으로 담아 요청 이벤트를 먼저 보낸다.
 */
private class Exchange(
    private val sink: EventSink,
    val id: Long,
    private val startNanos: Long,
    private val requestEvent: (HttpBody?) -> Message.NetworkRequest,
) {
    private val requestSent = AtomicBoolean(false)
    private val finished = AtomicBoolean(false)

    /** OkHttp에 넘길 요청. 바디를 복사하려고 감쌌을 수 있다. */
    lateinit var outgoing: Request

    /** 요청 바디를 다 쓰기 전에 끝날 때 담을 바디. */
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
 * 지나가는 바이트의 앞 [limit]바이트를 복사해 두고 전체 크기를 센다.
 *
 * 크기를 알면 그 크기의 배열 하나에 바로 담는다. 모를 때만 두 배씩 늘린다. 다 담은 배열이 꼭 맞으면 복사 없이
 * 그대로 내준다. 앱 스레드에서 큰 바디의 사본을 여러 번 만들지 않기 위해서다.
 */
private class BodyCopy(private val limit: Long, declaredSize: Long) {
    private var bytes = ByteArray(
        if (declaredSize in 0..limit) declaredSize.toInt() else minOf(limit, INITIAL_CAPACITY.toLong()).toInt(),
    )
    private var length = 0

    var size = 0L
        private set

    val overflowed: Boolean get() = size > limit

    // 세그먼트를 공유하지 않고 바이트를 옮겨 담는다. 작은 조각을 공유하면 조각마다 8KB 버퍼가 붙잡힌다.
    private val into = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)

        override fun write(b: ByteArray, off: Int, len: Int) {
            System.arraycopy(b, off, bytes, length, len)
            length += len
        }
    }

    /** [source]의 [offset]부터 [byteCount]바이트를 본다. [source]는 소비하지 않는다. */
    fun add(source: Buffer, offset: Long, byteCount: Long) {
        size += byteCount
        val take = minOf(byteCount, limit - length)
        if (take <= 0) return
        ensureCapacity(length + take.toInt())
        source.copyTo(into, offset, take)
    }

    /** 처음부터 다시 담는다. 같은 바디를 다시 쓸 때(재시도) 쓴다. */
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
 * 앱의 요청 바디를 감싸, OkHttp가 보낼 때 지나가는 바이트를 [copy]에 담는다. 다 쓰면 [onWritten]을 한 번 부른다.
 * 크기·형식·한 번만 쓸 수 있는지는 원래 바디를 그대로 따른다.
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
        // 재시도·리디렉션으로 다시 쓰일 때는 이미 담았으면 그대로 넘긴다.
        if (written) return delegate.writeTo(sink)
        synchronized(copy) { copy.reset() }
        val tee = CopyingSink(sink, copy).buffer()
        delegate.writeTo(tee)
        tee.emit()
        written = true
        quietly { onWritten(captured()) }
    }

    /** 지금까지 담은 바디. 다 쓰지 못했으면 잘린 것으로 표시한다. */
    fun captured(): HttpBody = synchronized(copy) {
        val data = copy.toByteArray()
        val complete = written && !copy.overflowed
        HttpBody(data, if (complete) data.size.toLong() else declaredSize, truncated = !complete)
    }
}

/** 쓰는 바이트를 [downstream]으로 넘기면서 [copy]에 담는다. 담다가 실패해도 쓰기는 그대로 이어진다. */
private class CopyingSink(private val downstream: Sink, private val copy: BodyCopy) : Sink {
    override fun write(source: Buffer, byteCount: Long) {
        quietly { synchronized(copy) { copy.add(source, 0, byteCount) } }
        downstream.write(source, byteCount)
    }

    override fun flush() = downstream.flush()

    override fun timeout(): Timeout = downstream.timeout()

    // 원래 바디가 sink를 닫아도 OkHttp의 sink는 OkHttp가 닫는다. 앞에서 쓴 것만 내보낸다.
    override fun close() = Unit
}

/**
 * 앱이 읽는 바이트를 그대로 넘기면서 사본을 만든다. 미리 읽지 않으므로 앱은 원래와 같은 때에 받는다.
 *
 * 끝까지 읽었거나 닫히면 [onEnd]를, 읽다가 실패하면 [onError]를 부른다. 둘을 합쳐 한 번만 부른다.
 */
private class TeeSource(
    delegate: Source,
    copy: BodyCopy,
    private val declaredSize: Long,
    private val onEnd: (HttpBody) -> Unit,
    private val onError: (Throwable) -> Unit,
) : ForwardingSource(delegate) {
    /** 끝 이벤트를 보내고 나면 `null`. */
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
        // 다 읽지 않고 닫았으면 원래 크기는 응답이 알려준 값뿐이다. 그것도 없으면 알 수 없다.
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

/** 수집 경로의 어떤 실패도 앱으로 나가지 않게 한다. 실패하면 `null`. */
private inline fun <T> quietly(block: () -> T): T? = try {
    block()
} catch (t: Throwable) {
    runCatching { AndroidLog.warn("네트워크 이벤트를 수집하지 못했다", t) }
    null
}
