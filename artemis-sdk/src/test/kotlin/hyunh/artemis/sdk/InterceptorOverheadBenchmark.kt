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
 * 인터셉터가 요청 하나에 더하는 시간을 잰다. 검증 명령(`check`)에서는 건너뛴다. 시간 측정은 실행 환경에
 * 따라 흔들려 통과·실패 판정에 쓸 수 없기 때문이다. 수치를 보려면 다음처럼 따로 돌린다.
 *
 * ```
 * ./gradlew :artemis-sdk:testDebugUnitTest --tests "*InterceptorOverheadBenchmark" -Partemis.benchmark=true
 * ```
 *
 * 소켓의 시간 편차를 빼려고 실제 네트워크 대신, Artemis 인터셉터 뒤에 고정 응답을 돌려주는 인터셉터를 둔다.
 * OkHttp 호출 경로는 그대로 탄다. 세 경우를 라운드마다 번갈아 재고, 인터셉터가 없는 경우와의 중앙값 차이를
 * 인터셉터의 비용으로 본다. 결과는 `build/reports/benchmark/interceptor-overhead.txt`에도 남긴다.
 */
class InterceptorOverheadBenchmark {
    private enum class Mode(val label: String) {
        None("인터셉터 없음"),
        Disconnected("연결 안 됨 (그대로 통과)"),
        Connected("연결됨 (수집)"),
    }

    private data class Case(val name: String, val request: () -> Request, val responseBody: ByteArray)

    private val buffer = EventBuffer()

    @Volatile private var draining = true

    /** 실제 세션처럼 앱 스레드 밖에서 이벤트를 꺼내 직렬화한다. 요청 경로에는 포함되지 않는다. */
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
        assumeTrue("측정은 -Partemis.benchmark=true일 때만 돈다", System.getProperty("artemis.benchmark") == "true")

        val json = "application/json".toMediaType()
        val smallRequest = """{"query":"artemis","page":1,"filters":["a","b","c"],"note":"${"x".repeat(120)}"}"""
        val cases = listOf(
            Case(
                name = "작은 POST (요청 ${smallRequest.length}B, 응답 1KB)",
                request = { Request.Builder().url("http://example.test/items").header("Authorization", "Bearer token").post(smallRequest.toRequestBody(json)).build() },
                responseBody = ByteArray(1_024) { 'a'.code.toByte() },
            ),
            Case(
                name = "큰 GET (응답 1MB)",
                request = { Request.Builder().url("http://example.test/large").build() },
                responseBody = ByteArray(1_048_576) { 'b'.code.toByte() },
            ),
        )

        val report = buildString {
            appendLine("Artemis 인터셉터 요청당 추가 시간 (JVM ${System.getProperty("java.version")}, ${System.getProperty("os.name")} ${System.getProperty("os.arch")})")
            appendLine("측정: 라운드 ${ROUNDS}회 × 경우마다 ${CALLS_PER_ROUND}회, 예열 ${WARMUP_ROUNDS}라운드 제외")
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
        appendLine(String.format("%-28s %10s %10s %10s %14s", "경우", "중앙값", "p90", "p99", "추가(중앙값)"))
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
