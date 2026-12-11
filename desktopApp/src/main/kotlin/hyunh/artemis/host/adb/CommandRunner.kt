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

/** The result of running one external command. */
data class CommandResult(val exitCode: Int, val stdout: String, val stderr: String)

/** Runs external commands. Tests replace it with a fake to verify output parsing without adb. */
fun interface CommandRunner {
    /** @throws IOException if the command could not be started or did not finish in time */
    suspend fun run(command: List<String>): CommandResult
}

/**
 * Runs commands with [ProcessBuilder]. Kills the process forcibly if it does not finish within [timeout] or is
 * cancelled.
 *
 * Even after a command ends, its output does not end if a child process it spawned inherited the output pipe and keeps
 * it open. That happens when the adb client starts the adb server. So after the command ends we wait only [outputGrace]
 * more for output and build the result from what has been read by then. The command itself succeeded, so this is not
 * treated as a failure.
 */
class ProcessCommandRunner(
    private val timeout: Duration = 10.seconds,
    private val outputGrace: Duration = 1.seconds,
) : CommandRunner {
    override suspend fun run(command: List<String>): CommandResult = withContext(Dispatchers.IO) {
        val process = ProcessBuilder(command).start()
        try {
            process.outputStream.close()
            // Read stdout and stderr separately so the process does not stall on a full output pipe. Reads block, so
            // they run outside the coroutine (in futures); on cancellation, killing the process ends them. Accumulate
            // what is read in buffers so the content so far can be taken even if the output never ends.
            val executor = Dispatchers.IO.asExecutor()
            val stdout = ByteArrayOutputStream()
            val stderr = ByteArrayOutputStream()
            val stdoutDone = CompletableFuture.runAsync({ process.inputStream.copyTo(stdout) }, executor)
            val stderrDone = CompletableFuture.runAsync({ process.errorStream.copyTo(stderr) }, executor)
            val exited = withTimeoutOrNull(timeout) { process.onExit().await() }
                ?: throw IOException("${command.first()} did not finish within $timeout")
            withTimeoutOrNull(outputGrace) {
                stdoutDone.await()
                stderrDone.await()
            }
            // ByteArrayOutputStream is synchronized, so what has been read can be taken safely even while still
            // writing.
            CommandResult(exited.exitValue(), stdout.toString(Charsets.UTF_8), stderr.toString(Charsets.UTF_8))
        } finally {
            if (process.isAlive) process.destroyForcibly()
            // If reads are still pending, close the pipes so the reader threads can be released.
            runCatching { process.inputStream.close() }
            runCatching { process.errorStream.close() }
        }
    }
}
