package hyunh.artemis.host.adb

import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.io.path.Path
import kotlin.io.path.absolutePathString
import kotlin.io.path.createTempDirectory
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTime
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** Starts real processes, but runs the JVM running this test instead of adb, so it works on any PC. */
class ProcessCommandRunnerTest {
    private val java = Path(System.getProperty("java.home"), "bin", "java").absolutePathString()

    @Test
    fun `FR-CON-01 the command runner returns exit code, stdout and stderr`() = runBlocking {
        val result = ProcessCommandRunner().run(listOf(java, "-version"))
        assertEquals(0, result.exitCode)
        // `java -version` prints to stderr.
        assertContains(result.stderr, "version")
    }

    /**
     * A test program. With no arguments it spawns a child that inherits its output, prints one line and exits right
     * away (like the adb client starting the adb server). With `child` it stays alive a few seconds; with `hang` it
     * never exits on its own.
     */
    private val program = createTempDirectory("artemis-runner-test").resolve("HoldsOutput.java").also { source ->
        source.writeText(
            """
            public class HoldsOutput {
                public static void main(String[] args) throws Exception {
                    if (args.length > 0 && args[0].equals("child")) { Thread.sleep(6_000); return; }
                    if (args.length > 0 && args[0].equals("hang")) { Thread.sleep(60_000); return; }
                    new ProcessBuilder(System.getProperty("java.home") + "/bin/java", "${source.toString().replace("\\", "\\\\")}", "child")
                        .inheritIO().start();
                    System.out.println("List of devices attached");
                }
            }
            """.trimIndent(),
        )
    }

    @Test
    fun `FR-CON-05 returns the result without waiting when the command ended but a child keeps the output open`() {
        // Waiting for the output to close would stall the connection attempt until the child exits, and failing on the
        // time limit would treat a successful command as failed. Once the command ends, wait only briefly for output
        // and build the result from what was read.
        lateinit var result: CommandResult
        val elapsed = measureTime {
            result = runBlocking { ProcessCommandRunner(timeout = 10.seconds).run(listOf(java, program.toString())) }
        }
        assertEquals(0, result.exitCode)
        assertContains(result.stdout, "List of devices attached")
        assertTrue(elapsed < 5.seconds, "waited ${elapsed} for the child to close the output")
    }

    @Test
    fun `FR-CON-05 a command not finishing within the time limit is killed and reported as failed`() {
        val elapsed = measureTime {
            assertFailsWith<IOException> {
                runBlocking { ProcessCommandRunner(timeout = 2.seconds).run(listOf(java, program.toString(), "hang")) }
            }
        }
        assertTrue(elapsed < 6.seconds, "stalled for ${elapsed}, past the 2-second time limit")
    }

    @Test
    fun `FR-CON-01 a missing executable is reported as IOException`() {
        assertFailsWith<IOException> {
            runBlocking { ProcessCommandRunner().run(listOf("/nonexistent/artemis-no-such-adb")) }
        }
    }
}
