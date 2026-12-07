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

/** The request a single button triggers. */
data class Scenario(val group: String, val label: String, val build: (LocalServer) -> Request, val followRedirects: Boolean = true)

/** Result of one request. A person compares it against what the Host shows. */
data class ScenarioResult(val label: String, val summary: String)

/**
 * Runs the network scenarios. The integration code is exactly as in the public instructions: apart from adding
 * [ArtemisInterceptor] to the `OkHttpClient`, it knows nothing about Artemis.
 */
class NetworkLab {
    private val server = LocalServer()

    private val client = OkHttpClient.Builder()
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .addInterceptor(ArtemisInterceptor())
        .build()

    /**
     * Client that receives 3xx as is. If redirects were followed, an application interceptor would see only the final
     * response.
     */
    private val noRedirectClient = client.newBuilder().followRedirects(false).build()

    suspend fun start() = withContext(Dispatchers.IO) { server.start() }

    fun close() = server.close()

    /** Sends the request and reads the response body to the end. Failures are returned as results too. */
    suspend fun run(scenario: Scenario): ScenarioResult = withContext(Dispatchers.IO) {
        val started = TimeSource.Monotonic.markNow()
        val summary = try {
            val http = if (scenario.followRedirects) client else noRedirectClient
            http.newCall(scenario.build(server)).execute().use { response ->
                val size = response.body.bytes().size
                "${response.code} · ${size}B · ${started.elapsedNow().inWholeMilliseconds}ms"
            }
        } catch (e: Exception) {
            // Also show the message so it can be compared with the failure reason shown on the Host.
            "${e.javaClass.simpleName}: ${e.message} · ${started.elapsedNow().inWholeMilliseconds}ms"
        }
        ScenarioResult("${scenario.group} / ${scenario.label}", summary)
    }

    /** Sends [count] requests, [parallelism] at a time. Progress is reported through [onProgress]. */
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

    /** Changes the configuration API. Has no effect in release (no-op). */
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

        /** Same as the SDK's default body limit. The value restored when the small limit is turned off. */
        const val DEFAULT_BODY_LIMIT = 4L * 1024 * 1024
        private const val PROGRESS_STEP = 100
        private const val MIB = 1_048_576

        private val JSON = "application/json".toMediaType()

        private fun jsonBody(method: String) = """{"from":"sample","method":"$method","items":[1,2,3]}""".toRequestBody(JSON)

        val scenarios: List<Scenario> = buildList {
            // Methods (SMP-NET-01)
            add(Scenario("Method", "GET", { Request.Builder().url(it.url("/echo")).build() }))
            listOf("POST", "PUT", "PATCH", "DELETE").forEach { method ->
                add(Scenario("Method", method, { Request.Builder().url(it.url("/echo")).method(method, jsonBody(method)).build() }))
            }
            // Status codes (SMP-NET-02)
            listOf(200, 404, 500).forEach { code ->
                add(Scenario("Status", "$code", { Request.Builder().url(it.url("/status/$code")).build() }))
            }
            add(Scenario("Status", "301", { Request.Builder().url(it.url("/status/301")).build() }, followRedirects = false))
            // Response kinds (SMP-NET-03)
            listOf("JSON" to "/json", "Text" to "/text", "Binary" to "/binary", "Empty 204" to "/empty").forEach { (label, path) ->
                add(Scenario("Body", label, { Request.Builder().url(it.url(path)).build() }))
            }
            // Large bodies (SMP-NET-04)
            add(Scenario("Large", "${LocalServer.LARGE_BODY_BYTES / MIB}MB response", { Request.Builder().url(it.url("/large")).build() }))
            add(
                Scenario("Large", "${LocalServer.LARGE_BODY_BYTES / MIB}MB request", {
                    Request.Builder().url(it.url("/echo"))
                        .post("x".repeat(LocalServer.LARGE_BODY_BYTES).toRequestBody("text/plain".toMediaType())).build()
                }),
            )
            // Failures (SMP-NET-05)
            add(Scenario("Failure", "Refused", { Request.Builder().url("http://${LocalServer.HOST}:${it.closedPort}/").build() }))
            add(Scenario("Failure", "Timeout", { Request.Builder().url(it.url("/slow")).build() }))
            // Sensitive headers (SMP-NET-06)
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
