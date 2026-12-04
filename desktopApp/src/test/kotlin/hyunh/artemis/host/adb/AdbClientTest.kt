package hyunh.artemis.host.adb

import kotlinx.coroutines.test.runTest
import java.io.IOException
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AdbClientTest {
    private val adbPath = Path.of("/sdk/platform-tools/adb")

    /** 받은 명령을 기록하고 정해 둔 결과를 돌려주는 가짜 실행기. */
    private class FakeRunner(var result: CommandResult = CommandResult(0, "", "")) : CommandRunner {
        val commands = mutableListOf<List<String>>()
        var failure: IOException? = null
        override suspend fun run(command: List<String>): CommandResult {
            commands += command
            failure?.let { throw it }
            return result
        }
    }

    private fun client(runner: CommandRunner, path: Path? = adbPath) = AdbClient(locate = { path }, runner = runner)

    @Test
    fun `FR-CON-01 adb devices 출력에서 기기마다 serial과 상태와 모델을 읽는다`() = runTest {
        val output = """
            * daemon not running; starting now at tcp:5037
            * daemon started successfully
            List of devices attached
            emulator-5554          device product:sdk_gphone64_arm64 model:sdk_gphone64_arm64 device:emu64a transport_id:1
            R58M123                unauthorized usb:1-1 transport_id:3
            0123456789ABCDEF       offline transport_id:4
            HT7A1B                 no permissions (user in plugdev group; are your udev rules wrong?); see [http://developer.android.com/tools/device.html] usb:1-2 transport_id:5

        """.trimIndent()
        val runner = FakeRunner(CommandResult(0, output, ""))

        val devices = client(runner).devices()

        assertEquals(listOf(adbPath.toString(), "devices", "-l"), runner.commands.single())
        assertEquals(
            listOf(
                Device("emulator-5554", DeviceState.Online, "sdk gphone64 arm64"),
                Device("R58M123", DeviceState.Unauthorized),
                Device("0123456789ABCDEF", DeviceState.Offline),
                Device("HT7A1B", DeviceState.NoPermissions),
            ),
            devices,
        )
    }

    @Test
    fun `FR-CON-01 기기가 없으면 빈 목록이다`() = runTest {
        val runner = FakeRunner(CommandResult(0, "List of devices attached\n\n", ""))
        assertEquals(emptyList(), client(runner).devices())
    }

    @Test
    fun `FR-CON-01 forward는 기기를 지정해 abstract 소켓에 잇고 할당된 포트를 돌려준다`() = runTest {
        val runner = FakeRunner(CommandResult(0, "55065\n", ""))

        val port = client(runner).forward("emulator-5554", "artemis")

        assertEquals(55065, port)
        assertEquals(
            listOf(adbPath.toString(), "-s", "emulator-5554", "forward", "tcp:0", "localabstract:artemis"),
            runner.commands.single(),
        )
    }

    @Test
    fun `FR-CON-01 forward 제거는 기기와 포트를 지정한다`() = runTest {
        val runner = FakeRunner()
        client(runner).removeForward("emulator-5554", 55065)
        assertEquals(
            listOf(adbPath.toString(), "-s", "emulator-5554", "forward", "--remove", "tcp:55065"),
            runner.commands.single(),
        )
    }

    @Test
    fun `FR-CON-06 기기의 unix 소켓 목록에서 listen 중인 abstract 소켓만 읽는다`() = runTest {
        val output = """
            Num       RefCount Protocol Flags    Type St Inode Path
            0000000000000000: 00000002 00000000 00010000 0001 01 8926025 @artemis_com.example.app_0
            0000000000000000: 00000003 00000000 00000000 0001 03 8926100 @artemis_com.example.app_0
            0000000000000000: 00000002 00000000 00010000 0001 01 8926030 @artemis_com.example.app_95
            0000000000000000: 00000002 00000000 00010000 0001 01 13000 /dev/socket/zygote
            0000000000000000: 00000002 00000000 00010000 0001 01 13001 @chrome_devtools_remote
            0000000000000000: 00000002 00000000 00010000 0001 01 13002
            0000000000000000: 00000002 00000000 00000000 0002 01 13003 @not_listening

        """.trimIndent()
        val runner = FakeRunner(CommandResult(0, output, ""))

        val sockets = client(runner).listeningSockets("R58M123")

        assertEquals(listOf(adbPath.toString(), "-s", "R58M123", "shell", "cat", "/proc/net/unix"), runner.commands.single())
        assertEquals(listOf("artemis_com.example.app_0", "artemis_com.example.app_95", "chrome_devtools_remote"), sockets)
    }

    @Test
    fun `FR-CON-01 포트를 모르는 포워드는 목록에서 그 기기의 그 소켓으로 가는 것만 찾아 지운다`() = runTest {
        val list = """
            R58M123 tcp:55065 localabstract:artemis
            R58M123 tcp:9222 localabstract:chrome_devtools_remote
            emulator-5554 tcp:55066 localabstract:artemis
            R58M123 tcp:55067 localabstract:artemis
            R58M123 localabstract:foo tcp:1234

        """.trimIndent()
        val commands = mutableListOf<List<String>>()
        val runner = CommandRunner { command ->
            commands += command
            CommandResult(0, if ("--list" in command) list else "", "")
        }

        client(runner).removeForwards("R58M123", "artemis")

        val adb = adbPath.toString()
        assertEquals(
            listOf(
                listOf(adb, "forward", "--list"),
                listOf(adb, "-s", "R58M123", "forward", "--remove", "tcp:55065"),
                listOf(adb, "-s", "R58M123", "forward", "--remove", "tcp:55067"),
            ),
            commands,
        )
    }

    @Test
    fun `NFR-USE-02 adb가 실패하면 adb가 남긴 메시지를 담아 알린다`() = runTest {
        val runner = FakeRunner(CommandResult(1, "", "error: device 'xyz' not found\n"))
        val e = assertFailsWith<AdbException.CommandFailed> { client(runner).forward("xyz", "artemis") }
        assertEquals("error: device 'xyz' not found", e.message)
    }

    @Test
    fun `NFR-USE-02 해석할 수 없는 출력이나 실행 실패도 adb 실패로 알린다`() = runTest {
        val garbage = FakeRunner(CommandResult(0, "something else\n", ""))
        assertFailsWith<AdbException.CommandFailed> { client(garbage).devices() }
        assertFailsWith<AdbException.CommandFailed> { client(FakeRunner(CommandResult(0, "oops", ""))).forward("s", "artemis") }

        val broken = FakeRunner().apply { failure = IOException("Permission denied") }
        val e = assertFailsWith<AdbException.CommandFailed> { client(broken).devices() }
        assertContains(e.message.orEmpty(), "Permission denied")
    }

    @Test
    fun `NFR-USE-02 adb를 찾지 못하면 실행하지 않고 NotFound를 알린다`() = runTest {
        val runner = FakeRunner()
        assertFailsWith<AdbException.NotFound> { client(runner, path = null).devices() }
        assertEquals(emptyList(), runner.commands)
    }
}
