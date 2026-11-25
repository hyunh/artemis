package hyunh.artemis.host.adb

import kotlinx.coroutines.runBlocking
import java.io.IOException
import kotlin.io.path.Path
import kotlin.io.path.absolutePathString
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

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
    fun `FR-CON-01 실행 파일이 없으면 IOException으로 알린다`() {
        assertFailsWith<IOException> {
            runBlocking { ProcessCommandRunner().run(listOf("/nonexistent/artemis-no-such-adb")) }
        }
    }
}
