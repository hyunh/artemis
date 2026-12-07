package hyunh.artemis.sdk

import hyunh.artemis.proto.ProtobufMessageCodec
import hyunh.artemis.sdk.internal.EventBuffer
import hyunh.artemis.sdk.internal.Settings
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assume.assumeTrue
import java.io.File
import java.util.concurrent.locks.LockSupport
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test

/**
 * Measures the time the interceptor adds to each request. Skipped by the verification command (`check`), because
 * timings vary with the environment and cannot decide pass or fail. To see the numbers, run it separately like this.
 *
 * ```
 * ./gradlew :artemis-sdk:testDebugUnitTest --tests "*InterceptorOverheadBenchmark" -Partemis.benchmark=true
 * ```
 *
 * To remove socket timing variance, an interceptor returning a fixed response is placed after the Artemis interceptor
 * instead of a real network. The OkHttp call path is still taken. The three cases are measured alternately each round,
 * and the median difference from the case without the interceptor is taken as the interceptor's cost. Results are also
 * written to `build/reports/benchmark/interceptor-overhead.txt`.
 */
class InterceptorOverheadBenchmark {
    private enum class Mode(val label: String) {
        None("No interceptor"),
        Disconnected("Disconnected (pass-through)"),
        Connected("Connected (capturing)"),
    }

    private data class Case(val name: String, val request: () -> Request, val responseBody: ByteArray)

    private val buffer = EventBuffer()

    @Volatile private var draining = true

    /** Takes events off the app thread and serializes them, like a real session. Not part of the request path. */
    private val drainer = thread(name = "benchmark-drain", isDaemon = true) {
        while (draining) {
            val event = buffer.poll()
            if (event == null) LockSupport.parkNanos(50_000) else ProtobufMessageCodec.encode(event)
        }
    }

    @AfterTest
    fun tearDown() {
        draining = false
        drainer.join()
        Artemis.collector.detach(buffer)
        Artemis.settings.current = Settings()
    }

    @Test
    fun measure() {
        assumeTrue("measurement runs only with -Partemis.benchmark=true", System.getProperty("artemis.benchmark") == "true")

        val json = "application/json".toMediaType()
        val smallRequest = """{"query":"artemis","page":1,"filters":["a","b","c"],"note":"${"x".repeat(120)}"}"""
        val cases = listOf(
            Case(
                name = "Small POST (request ${smallRequest.length}B, response 1KB)",
                request = { Request.Builder().url("http://example.test/items").header("Authorization", "Bearer token").post(smallRequest.toRequestBody(json)).build() },
                responseBody = ByteArray(1_024) { 'a'.code.toByte() },
            ),
            Case(
                name = "Large GET (response 1MB)",
                request = { Request.Builder().url("http://example.test/large").build() },
                responseBody = ByteArray(1_048_576) { 'b'.code.toByte() },
            ),
        )

        val report = buildString {
            appendLine("Artemis interceptor added time per request (JVM ${System.getProperty("java.version")}, ${System.getProperty("os.name")} ${System.getProperty("os.arch")})")
            appendLine("Measured: ${ROUNDS} rounds × ${CALLS_PER_ROUND} calls per case, excluding ${WARMUP_ROUNDS} warm-up rounds")
            cases.forEach { case -> appendCase(case) }
        }
        println(report)
        File("build/reports/benchmark").apply { mkdirs() }.resolve("interceptor-overhead.txt").writeText(report)
    }

    private fun StringBuilder.appendCase(case: Case) {
        val canned = Interceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .header("Content-Type", "application/json")
                .header("Set-Cookie", "session=secret")
                .body(case.responseBody.toResponseBody("application/json".toMediaType()))
                .build()
        }
        val base = OkHttpClient.Builder().addInterceptor(canned).build()
        val clients = mapOf(
            Mode.None to base,
            Mode.Disconnected to base.newBuilder().apply { interceptors().add(0, ArtemisInterceptor()) }.build(),
            Mode.Connected to base.newBuilder().apply { interceptors().add(0, ArtemisInterceptor()) }.build(),
        )
        val samples = Mode.entries.associateWith { LongArray(ROUNDS * CALLS_PER_ROUND) }

        repeat(WARMUP_ROUNDS + ROUNDS) { round ->
            Mode.entries.forEach { mode ->
                if (mode == Mode.Connected) Artemis.collector.attach(buffer) else Artemis.collector.detach(buffer)
                val client = clients.getValue(mode)
                repeat(CALLS_PER_ROUND) { call ->
                    val started = System.nanoTime()
                    client.newCall(case.request()).execute().use { it.body.bytes() }
                    val elapsed = System.nanoTime() - started
                    if (round >= WARMUP_ROUNDS) samples.getValue(mode)[(round - WARMUP_ROUNDS) * CALLS_PER_ROUND + call] = elapsed
                }
            }
        }
        Artemis.collector.detach(buffer)

        val baseline = samples.getValue(Mode.None).percentile(50)
        appendLine()
        appendLine("[${case.name}]")
        appendLine(String.format("%-28s %10s %10s %10s %14s", "Case", "Median", "p90", "p99", "Added (median)"))
        Mode.entries.forEach { mode ->
            val s = samples.getValue(mode)
            val median = s.percentile(50)
            appendLine(
                String.format(
                    "%-28s %8.1fµs %8.1fµs %8.1fµs %12.1fµs",
                    mode.label, median / 1e3, s.percentile(90) / 1e3, s.percentile(99) / 1e3, (median - baseline) / 1e3,
                ),
            )
        }
    }

    private fun LongArray.percentile(p: Int): Long = sorted()[((size - 1) * p) / 100]

    private companion object {
        const val WARMUP_ROUNDS = 3
        const val ROUNDS = 10
        const val CALLS_PER_ROUND = 500
    }
}
