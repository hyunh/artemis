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

/** 실제 프로세스를 띄우지만 adb 대신 이 테스트를 돌리는 JVM을 실행하므로 어느 PC에서든 돈다. */
class ProcessCommandRunnerTest {
    private val java = Path(System.getProperty("java.home"), "bin", "java").absolutePathString()

    @Test
    fun `FR-CON-01 명령 실행기는 종료 코드와 stdout과 stderr를 돌려준다`() = runBlocking {
        val result = ProcessCommandRunner().run(listOf(java, "-version"))
        assertEquals(0, result.exitCode)
        // `java -version`은 stderr로 출력한다.
        assertContains(result.stderr, "version")
    }

    /**
     * 테스트용 프로그램. 인자 없이 돌면 출력을 물려받은 자식을 띄우고 출력 한 줄을 남긴 뒤 바로 끝난다(adb
     * 클라이언트가 adb 서버를 띄우는 상황). `child`면 몇 초 살아 있고, `hang`이면 스스로 끝나지 않는다.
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
    fun `FR-CON-05 명령이 끝났는데 자식 프로세스가 출력을 열어 두어도 기다리지 않고 결과를 돌려준다`() {
        // 출력이 닫히기를 끝까지 기다리면 연결 시도가 자식이 끝날 때까지 멈추고, 시간 제한으로 실패 처리하면
        // 성공한 명령을 실패로 본다. 명령이 끝나면 출력은 잠깐만 더 기다리고 읽은 데까지로 결과를 낸다.
        lateinit var result: CommandResult
        val elapsed = measureTime {
            result = runBlocking { ProcessCommandRunner(timeout = 10.seconds).run(listOf(java, program.toString())) }
        }
        assertEquals(0, result.exitCode)
        assertContains(result.stdout, "List of devices attached")
        assertTrue(elapsed < 5.seconds, "자식이 출력을 닫을 때까지 ${elapsed} 동안 기다렸다")
    }

    @Test
    fun `FR-CON-05 명령이 시간 제한 안에 끝나지 않으면 강제로 끝내고 실패로 알린다`() {
        val elapsed = measureTime {
            assertFailsWith<IOException> {
                runBlocking { ProcessCommandRunner(timeout = 2.seconds).run(listOf(java, program.toString(), "hang")) }
            }
        }
        assertTrue(elapsed < 6.seconds, "시간 제한(2초)을 넘겨 ${elapsed} 동안 멈췄다")
    }

    @Test
    fun `FR-CON-01 실행 파일이 없으면 IOException으로 알린다`() {
        assertFailsWith<IOException> {
            runBlocking { ProcessCommandRunner().run(listOf("/nonexistent/artemis-no-such-adb")) }
        }
    }
}
