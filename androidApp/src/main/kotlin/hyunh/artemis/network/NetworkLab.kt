package hyunh.artemis.network

import hyunh.artemis.sdk.Artemis
import hyunh.artemis.sdk.ArtemisInterceptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.TimeSource

/** 버튼 하나가 일으키는 요청. */
data class Scenario(val group: String, val label: String, val build: (LocalServer) -> Request, val followRedirects: Boolean = true)

/** 요청 하나의 결과. 사람이 Host 표시와 대조하는 값이다. */
data class ScenarioResult(val label: String, val summary: String)

/**
 * 네트워크 시나리오를 실행한다. 연동 코드는 공개 안내 그대로다. `OkHttpClient`에 [ArtemisInterceptor]를
 * 붙이는 것 말고는 Artemis를 알지 못한다.
 */
class NetworkLab {
    private val server = LocalServer()

    private val client = OkHttpClient.Builder()
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .addInterceptor(ArtemisInterceptor())
        .build()

    /** 3xx를 그대로 받는 클라이언트. 리디렉션을 따라가면 application 인터셉터는 최종 응답만 본다. */
    private val noRedirectClient = client.newBuilder().followRedirects(false).build()

    suspend fun start() = withContext(Dispatchers.IO) { server.start() }

    fun close() = server.close()

    /** 요청을 보내고 응답 바디를 끝까지 읽는다. 실패도 결과로 돌려준다. */
    suspend fun run(scenario: Scenario): ScenarioResult = withContext(Dispatchers.IO) {
        val started = TimeSource.Monotonic.markNow()
        val summary = try {
            val http = if (scenario.followRedirects) client else noRedirectClient
            http.newCall(scenario.build(server)).execute().use { response ->
                val size = response.body.bytes().size
                "${response.code} · ${size}B · ${started.elapsedNow().inWholeMilliseconds}ms"
            }
        } catch (e: Exception) {
            // Host에 보이는 실패 사유와 대조할 수 있게 메시지도 함께 보여준다.
            "${e.javaClass.simpleName}: ${e.message} · ${started.elapsedNow().inWholeMilliseconds}ms"
        }
        ScenarioResult("${scenario.group} / ${scenario.label}", summary)
    }

    /** [count]건을 [parallelism]개씩 동시에 보낸다. 진행은 [onProgress]로 알린다. */
    suspend fun burst(count: Int, parallelism: Int = 8, onProgress: (Int) -> Unit): ScenarioResult = withContext(Dispatchers.IO) {
        val started = TimeSource.Monotonic.markNow()
        val done = AtomicInteger()
        val failed = AtomicInteger()
        val permits = Semaphore(parallelism)
        coroutineScope {
            List(count) { index ->
                async {
                    permits.withPermit {
                        runCatching {
                            client.newCall(Request.Builder().url(server.url("/echo?n=$index")).build()).execute()
                                .use { it.body.bytes() }
                        }.onFailure { failed.incrementAndGet() }
                        val finished = done.incrementAndGet()
                        if (finished % PROGRESS_STEP == 0 || finished == count) onProgress(finished)
                    }
                }
            }.awaitAll()
        }
        ScenarioResult("Bulk / $count requests", "failed ${failed.get()} · ${started.elapsedNow().inWholeMilliseconds}ms")
    }

    /** 설정 API를 바꾼다. release(no-op)에서는 아무 효과가 없다. */
    fun applySettings(network: Boolean, maskApiKey: Boolean, smallBodyLimit: Boolean) {
        Artemis.configure {
            this.network = network
            if (maskApiKey) maskHeader(API_KEY_HEADER) else unmaskHeader(API_KEY_HEADER)
            maxBodyBytes = if (smallBodyLimit) SMALL_BODY_LIMIT else DEFAULT_BODY_LIMIT
        }
    }

    companion object {
        const val READ_TIMEOUT_SECONDS = 2L
        const val API_KEY_HEADER = "X-Api-Key"
        const val SMALL_BODY_LIMIT = 1_000L

        /** SDK의 바디 상한 기본값과 같다. 작은 상한을 끌 때 되돌리는 값이다. */
        const val DEFAULT_BODY_LIMIT = 4L * 1024 * 1024
        private const val PROGRESS_STEP = 100
        private const val MIB = 1_048_576

        private val JSON = "application/json".toMediaType()

        private fun jsonBody(method: String) = """{"from":"sample","method":"$method","items":[1,2,3]}""".toRequestBody(JSON)

        val scenarios: List<Scenario> = buildList {
            // 메서드 (SMP-NET-01)
            add(Scenario("Method", "GET", { Request.Builder().url(it.url("/echo")).build() }))
            listOf("POST", "PUT", "PATCH", "DELETE").forEach { method ->
                add(Scenario("Method", method, { Request.Builder().url(it.url("/echo")).method(method, jsonBody(method)).build() }))
            }
            // 상태 코드 (SMP-NET-02)
            listOf(200, 404, 500).forEach { code ->
                add(Scenario("Status", "$code", { Request.Builder().url(it.url("/status/$code")).build() }))
            }
            add(Scenario("Status", "301", { Request.Builder().url(it.url("/status/301")).build() }, followRedirects = false))
            // 응답 종류 (SMP-NET-03)
            listOf("JSON" to "/json", "Text" to "/text", "Binary" to "/binary", "Empty 204" to "/empty").forEach { (label, path) ->
                add(Scenario("Body", label, { Request.Builder().url(it.url(path)).build() }))
            }
            // 큰 바디 (SMP-NET-04)
            add(Scenario("Large", "${LocalServer.LARGE_BODY_BYTES / MIB}MB response", { Request.Builder().url(it.url("/large")).build() }))
            add(
                Scenario("Large", "${LocalServer.LARGE_BODY_BYTES / MIB}MB request", {
                    Request.Builder().url(it.url("/echo"))
                        .post("x".repeat(LocalServer.LARGE_BODY_BYTES).toRequestBody("text/plain".toMediaType())).build()
                }),
            )
            // 실패 (SMP-NET-05)
            add(Scenario("Failure", "Refused", { Request.Builder().url("http://${LocalServer.HOST}:${it.closedPort}/").build() }))
            add(Scenario("Failure", "Timeout", { Request.Builder().url(it.url("/slow")).build() }))
            // 민감 헤더 (SMP-NET-06)
            add(
                Scenario("Headers", "Sensitive", {
                    Request.Builder().url(it.url("/headers"))
                        .header("Authorization", "Bearer request-secret")
                        .header("Cookie", "session=request-secret")
                        .header("Proxy-Authorization", "Basic cHJveHk6c2VjcmV0")
                        .header(API_KEY_HEADER, "request-api-key")
                        .header("X-Custom", "visible")
                        .build()
                }),
            )
        }
    }
}
