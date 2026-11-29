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
import okio.BufferedSource
import okio.ForwardingSource
import okio.Sink
import okio.Source
import okio.Timeout
import okio.buffer
import java.io.ByteArrayOutputStream
import java.io.IOException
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
        val request = chain.request()
        // 연결되지 않았거나 꺼져 있으면 null이고, 요청에는 손대지 않는다.
        val exchange = quietly { begin(request, collector, settings) } ?: return chain.proceed(request)
        val response = try {
            chain.proceed(request)
        } catch (t: Throwable) {
            quietly { exchange.fail(describe(t)) }
            throw t
        }
        return quietly { observe(response, exchange, settings.current) } ?: response
    }

    /** 요청 이벤트를 보내고, 끝 이벤트를 보낼 [Exchange]를 돌려준다. 수집하지 않으면 `null`. */
    private fun begin(request: Request, collector: EventCollector, store: SettingsStore): Exchange? {
        val sink = collector.current ?: return null
        val settings = store.current
        if (!settings.network) return null

        val exchange = Exchange(sink, collector.newRequestId(), System.nanoTime())
        val startTimeMs = System.currentTimeMillis()
        val body = request.body
        val declaredSize = body?.let { quietly { it.contentLength() } } ?: HttpBody.UNKNOWN_SIZE
        sink.offer(
            Message.NetworkRequest(
                id = exchange.id,
                startTimeMs = startTimeMs,
                method = request.method,
                url = request.url.toString(),
                headers = requestHeaders(request, declaredSize).toEvent(settings),
                body = body?.let { copyRequestBody(it, declaredSize, captureLimit(settings)) },
            ),
        )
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

    /**
     * 요청 바디를 보내기 전에 [limit]까지 복사한다.
     *
     * 한 번만 읽을 수 있는 바디(one-shot, duplex)는 읽지 않는다. 그 밖의 바디는 `writeTo`를 한 번 더 부르게
     * 되며, 상한에 이르면 거기서 중단해 큰 바디를 끝까지 두 번 읽지 않는다.
     */
    private fun copyRequestBody(body: RequestBody, declaredSize: Long, limit: Long): HttpBody {
        val notCopied = HttpBody(ByteArray(0), declaredSize, truncated = declaredSize != 0L)
        if (limit == 0L || quietly { body.isDuplex() || body.isOneShot() } != false) return notCopied

        val copy = BodyCopy(limit)
        val complete = try {
            val sink = CopyingSink(copy).buffer()
            body.writeTo(sink)
            if (sink.isOpen) sink.flush()
            // writeTo가 중단 예외를 삼키고 정상으로 돌아올 수 있으므로 넘쳤는지 따로 본다.
            !copy.overflowed
        } catch (_: Throwable) {
            false
        }
        val data = copy.toByteArray()
        return HttpBody(data, if (complete) data.size.toLong() else declaredSize, truncated = !complete)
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

        val source = TeeSource(
            delegate = body.source(),
            limit = captureLimit(settings),
            declaredSize = declaredSize,
            onEnd = { exchange.respond(status, headers, it) },
            onError = { exchange.fail("HTTP $status 본문 수신 중 ${describe(it)}") },
        )
        return response.newBuilder().body(TeeResponseBody(body, source.buffer())).build()
    }

    private fun captureLimit(settings: Settings): Long = minOf(settings.maxBodyBytes, MAX_CAPTURED_BODY_BYTES)

    private fun Headers.toPairs(): List<Pair<String, String>> = List(size) { name(it) to value(it) }

    private fun List<Pair<String, String>>.toEvent(settings: Settings): List<HttpHeader> = map { (name, value) ->
        if (settings.isMasked(name)) HttpHeader(name, Settings.MASKED_VALUE, masked = true) else HttpHeader(name, value)
    }

    private fun describe(error: Throwable): String {
        val type = error.javaClass.simpleName.ifEmpty { error.javaClass.name }
        return error.message?.let { "$type: $it" } ?: type
    }
}

/** 요청 이벤트를 보낸 뒤의 상태. 끝 이벤트는 하나만 보낸다. */
private class Exchange(
    private val sink: EventSink,
    val id: Long,
    private val startNanos: Long,
) {
    private val finished = AtomicBoolean(false)

    fun respond(status: Int, headers: List<HttpHeader>, body: HttpBody?) {
        if (finished.compareAndSet(false, true)) {
            sink.offer(Message.NetworkResponse(id, status, headers, body, elapsedMs()))
        }
    }

    fun fail(reason: String) {
        if (finished.compareAndSet(false, true)) sink.offer(Message.NetworkFailure(id, reason, elapsedMs()))
    }

    private fun elapsedMs(): Long = (System.nanoTime() - startNanos) / 1_000_000
}

/** 지나가는 바이트의 앞 [limit]바이트를 복사해 두고 전체 크기를 센다. */
private class BodyCopy(private val limit: Long) {
    private val bytes = ByteArrayOutputStream()

    var size = 0L
        private set

    val overflowed: Boolean get() = size > limit

    /** [source]의 [offset]부터 [byteCount]바이트를 본다. [source]는 소비하지 않는다. */
    fun add(source: Buffer, offset: Long, byteCount: Long) {
        size += byteCount
        val take = minOf(byteCount, limit - bytes.size())
        // 세그먼트를 공유하지 않고 바이트를 옮겨 담는다. 작은 조각을 공유하면 조각마다 8KB 버퍼가 붙잡힌다.
        if (take > 0) source.copyTo(bytes, offset, take)
    }

    fun toByteArray(): ByteArray = bytes.toByteArray()
}

/** 요청 바디의 `writeTo`를 받아 [copy]에 담는다. 상한을 넘으면 예외로 쓰기를 중단시킨다. */
private class CopyingSink(private val copy: BodyCopy) : Sink {
    override fun write(source: Buffer, byteCount: Long) {
        copy.add(source, 0, byteCount)
        source.skip(byteCount)
        if (copy.overflowed) throw IOException("Artemis: 바디 상한에 이르러 사본 만들기를 중단한다")
    }

    override fun flush() = Unit

    override fun timeout(): Timeout = Timeout.NONE

    override fun close() = Unit
}

/**
 * 앱이 읽는 바이트를 그대로 넘기면서 사본을 만든다. 미리 읽지 않으므로 앱은 원래와 같은 때에 받는다.
 *
 * 끝까지 읽었거나 닫히면 [onEnd]를, 읽다가 실패하면 [onError]를 부른다. 둘을 합쳐 한 번만 부른다.
 */
private class TeeSource(
    delegate: Source,
    limit: Long,
    private val declaredSize: Long,
    private val onEnd: (HttpBody) -> Unit,
    private val onError: (Throwable) -> Unit,
) : ForwardingSource(delegate) {
    /** 끝 이벤트를 보내고 나면 `null`. */
    private var copy: BodyCopy? = BodyCopy(limit)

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
