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

    /** A fake runner that records the commands it receives and returns preset results. */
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
    fun `FR-CON-01 reads serial, state and model of each device from adb devices output`() = runTest {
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
    fun `FR-CON-01 no devices yields an empty list`() = runTest {
        val runner = FakeRunner(CommandResult(0, "List of devices attached\n\n", ""))
        assertEquals(emptyList(), client(runner).devices())
    }

    @Test
    fun `FR-CON-01 forward targets the device, connects to the abstract socket and returns the assigned port`() = runTest {
        val runner = FakeRunner(CommandResult(0, "55065\n", ""))

        val port = client(runner).forward("emulator-5554", "artemis")

        assertEquals(55065, port)
        assertEquals(
            listOf(adbPath.toString(), "-s", "emulator-5554", "forward", "tcp:0", "localabstract:artemis"),
            runner.commands.single(),
        )
    }

    @Test
    fun `FR-CON-01 removing a forward specifies the device and port`() = runTest {
        val runner = FakeRunner()
        client(runner).removeForward("emulator-5554", 55065)
        assertEquals(
            listOf(adbPath.toString(), "-s", "emulator-5554", "forward", "--remove", "tcp:55065"),
            runner.commands.single(),
        )
    }

    @Test
    fun `FR-CON-06 reads only listening abstract sockets from the device unix socket list`() = runTest {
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
    fun `FR-CON-01 a forward with unknown port is removed by finding only those to that socket on that device in the list`() = runTest {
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

    /** Answers each command by its words, as a device would. */
    private class ScriptedRunner(private val answer: (List<String>) -> String) : CommandRunner {
        val commands = mutableListOf<List<String>>()

        override suspend fun run(command: List<String>): CommandResult {
            commands += command
            return CommandResult(0, answer(command), "")
        }
    }

    private val resolved = "priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=false\ncom.example.app/.MainActivity\n"

    @Test
    fun `FR-LAY-07 restarting an app stops it and starts its launcher activity by name in its user space`() = runTest {
        val runner = ScriptedRunner { if ("resolve-activity" in it) resolved else "" }

        client(runner).restartApp("R58M123", "com.example.app", userId = 95)

        val device = listOf(adbPath.toString(), "-s", "R58M123", "shell")
        assertEquals(
            listOf(
                device + listOf("am", "force-stop", "--user", "95", "com.example.app"),
                device + listOf(
                    "cmd", "package", "resolve-activity", "--brief", "--user", "95",
                    "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", "com.example.app",
                ),
                device + listOf("am", "start", "--user", "95", "-n", "com.example.app/.MainActivity"),
            ),
            runner.commands,
        )
    }

    @Test
    fun `NFR-USE-02 a restart without a launcher activity or with a start error is reported as an adb failure`() = runTest {
        val noActivity = ScriptedRunner { if ("resolve-activity" in it) "No activity found\n" else "" }
        assertFailsWith<AdbException.CommandFailed> { client(noActivity).restartApp("R58M123", "com.example.app", 0) }
        assertEquals(2, noActivity.commands.size, "nothing is started")

        val startError = ScriptedRunner {
            when {
                "resolve-activity" in it -> resolved
                "start" in it -> "Starting: Intent { cmp=com.example.app/.MainActivity }\nError: Activity class does not exist.\n"
                else -> ""
            }
        }
        val error = assertFailsWith<AdbException.CommandFailed> { client(startError).restartApp("R58M123", "com.example.app", 0) }
        assertContains(error.message.orEmpty(), "Activity class does not exist")
    }

    @Test
    fun `NFR-USE-02 an adb failure is reported with the message adb left`() = runTest {
        val runner = FakeRunner(CommandResult(1, "", "error: device 'xyz' not found\n"))
        val e = assertFailsWith<AdbException.CommandFailed> { client(runner).forward("xyz", "artemis") }
        assertEquals("error: device 'xyz' not found", e.message)
    }

    @Test
    fun `NFR-USE-02 unparseable output and launch failures are also reported as adb failures`() = runTest {
        val garbage = FakeRunner(CommandResult(0, "something else\n", ""))
        assertFailsWith<AdbException.CommandFailed> { client(garbage).devices() }
        assertFailsWith<AdbException.CommandFailed> { client(FakeRunner(CommandResult(0, "oops", ""))).forward("s", "artemis") }

        val broken = FakeRunner().apply { failure = IOException("Permission denied") }
        val e = assertFailsWith<AdbException.CommandFailed> { client(broken).devices() }
        assertContains(e.message.orEmpty(), "Permission denied")
    }

    @Test
    fun `NFR-USE-02 when adb is not found it does not run and reports NotFound`() = runTest {
        val runner = FakeRunner()
        assertFailsWith<AdbException.NotFound> { client(runner, path = null).devices() }
        assertEquals(emptyList(), runner.commands)
    }
}
