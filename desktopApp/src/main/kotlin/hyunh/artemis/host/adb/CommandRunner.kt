package hyunh.artemis.host.adb

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.CompletableFuture
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** 외부 명령 하나의 실행 결과. */
data class CommandResult(val exitCode: Int, val stdout: String, val stderr: String)

/** 외부 명령을 실행한다. 테스트에서 가짜로 바꿔 adb 없이 출력 해석을 검증한다. */
fun interface CommandRunner {
    /** @throws IOException 명령을 시작하지 못했거나 시간 안에 끝나지 않았을 때 */
    suspend fun run(command: List<String>): CommandResult
}

/**
 * [ProcessBuilder]로 실행한다. [timeout] 안에 끝나지 않거나 취소되면 프로세스를 강제 종료한다.
 *
 * 명령이 끝나도, 그 명령이 띄운 자식 프로세스가 출력 파이프를 물려받아 열어 두면 출력이 끝나지 않는다. adb
 * 클라이언트가 adb 서버를 띄울 때가 그렇다. 그래서 명령이 끝난 뒤에는 출력을 [outputGrace]만큼만 더 기다리고,
 * 그때까지 읽은 내용으로 결과를 낸다. 명령 자체는 성공했으므로 실패로 보지 않는다.
 */
class ProcessCommandRunner(
    private val timeout: Duration = 10.seconds,
    private val outputGrace: Duration = 1.seconds,
) : CommandRunner {
    override suspend fun run(command: List<String>): CommandResult = withContext(Dispatchers.IO) {
        val process = ProcessBuilder(command).start()
        try {
            process.outputStream.close()
            // 출력 파이프가 차서 프로세스가 멈추지 않도록 stdout·stderr를 따로 읽는다.
            // 읽기는 블로킹이므로 코루틴 밖(future)에서 하고, 취소 시에는 프로세스를 죽여 읽기를 끝낸다.
            // 읽은 만큼 버퍼에 쌓아, 출력이 끝나지 않아도 그때까지의 내용을 꺼낼 수 있게 한다.
            val executor = Dispatchers.IO.asExecutor()
            val stdout = ByteArrayOutputStream()
            val stderr = ByteArrayOutputStream()
            val stdoutDone = CompletableFuture.runAsync({ process.inputStream.copyTo(stdout) }, executor)
            val stderrDone = CompletableFuture.runAsync({ process.errorStream.copyTo(stderr) }, executor)
            val exited = withTimeoutOrNull(timeout) { process.onExit().await() }
                ?: throw IOException("${command.first()}이(가) ${timeout} 안에 끝나지 않았다")
            withTimeoutOrNull(outputGrace) {
                stdoutDone.await()
                stderrDone.await()
            }
            // ByteArrayOutputStream은 동기화되어 있어, 아직 쓰는 중이어도 읽은 데까지 안전하게 꺼낸다.
            CommandResult(exited.exitValue(), stdout.toString(Charsets.UTF_8), stderr.toString(Charsets.UTF_8))
        } finally {
            if (process.isAlive) process.destroyForcibly()
            // 읽기가 끝나지 않은 채 남았다면 파이프를 닫아 읽기 스레드가 풀려날 수 있게 한다.
            runCatching { process.inputStream.close() }
            runCatching { process.errorStream.close() }
        }
    }
}
