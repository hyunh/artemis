package hyunh.artemis.host.adb

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.future.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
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

/** [ProcessBuilder]로 실행한다. 취소되거나 [timeout]을 넘기면 프로세스를 강제 종료한다. */
class ProcessCommandRunner(private val timeout: Duration = 10.seconds) : CommandRunner {
    override suspend fun run(command: List<String>): CommandResult = withContext(Dispatchers.IO) {
        val process = ProcessBuilder(command).start()
        try {
            process.outputStream.close()
            // 출력 파이프가 차서 프로세스가 멈추지 않도록 stdout·stderr를 따로 읽는다.
            // 읽기는 블로킹이므로 코루틴 밖(future)에서 하고, 취소 시에는 프로세스를 죽여 읽기를 끝낸다.
            val executor = Dispatchers.IO.asExecutor()
            val stdout = CompletableFuture.supplyAsync({ process.inputStream.readAllBytes() }, executor)
            val stderr = CompletableFuture.supplyAsync({ process.errorStream.readAllBytes() }, executor)
            val exited = withTimeoutOrNull(timeout) { process.onExit().await() }
                ?: throw IOException("${command.first()}이(가) ${timeout} 안에 끝나지 않았다")
            CommandResult(exited.exitValue(), stdout.await().decodeToString(), stderr.await().decodeToString())
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}
