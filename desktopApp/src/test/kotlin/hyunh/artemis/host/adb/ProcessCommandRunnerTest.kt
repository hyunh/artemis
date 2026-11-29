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

    @Test
    fun `FR-CON-05 명령이 끝난 뒤에도 자식 프로세스가 출력을 열어 두면 시간 제한 안에 실패로 끝낸다`() {
        // adb 클라이언트가 adb 서버를 띄우고 먼저 끝나는 상황을 흉내 낸다. 부모는 바로 끝나지만,
        // 출력을 물려받은 자식이 몇 초간 살아 있어 출력 읽기가 끝나지 않는다. 연결 시도가 여기서 멈추면
        // 재연결 루프 전체가 멈춘다.
        val source = createTempDirectory("artemis-runner-test").resolve("HoldsOutput.java")
        source.writeText(
            """
            public class HoldsOutput {
                public static void main(String[] args) throws Exception {
                    if (args.length > 0) { Thread.sleep(6_000); return; }
                    new ProcessBuilder(System.getProperty("java.home") + "/bin/java", "${source.toString().replace("\\", "\\\\")}", "child")
                        .inheritIO().start();
                }
            }
            """.trimIndent(),
        )
        val elapsed = measureTime {
            assertFailsWith<IOException> {
                runBlocking { ProcessCommandRunner(timeout = 3.seconds).run(listOf(java, source.toString())) }
            }
        }
        assertTrue(elapsed < 5.seconds, "시간 제한(3초)을 넘겨 ${elapsed} 동안 멈췄다")
    }

    @Test
    fun `FR-CON-01 실행 파일이 없으면 IOException으로 알린다`() {
        assertFailsWith<IOException> {
            runBlocking { ProcessCommandRunner().run(listOf("/nonexistent/artemis-no-such-adb")) }
        }
    }
}
