package hyunh.artemis.host.adb

import java.io.IOException
import java.nio.file.Path

/** One device as reported by `adb devices`. */
data class Device(val serial: String, val state: DeviceState, val model: String? = null) {
    /**
     * The name shown on screen. Includes the model name when known. A wireless connection shows the device serial and a
     * wireless marker instead of the long serial.
     */
    val displayName: String
        get() {
            val id = wirelessLabel(serial) ?: serial
            return model?.let { "$it ($id)" } ?: id
        }
}

/**
 * The name to show if [serial] belongs to a wireless adb connection; otherwise `null`.
 *
 * - Wireless debugging (Android 11+) uses an mDNS name as the serial:
 *   `adb-<device serial>-<random chars>._adb-tls-connect._tcp`. Only the device serial is kept
 * - A connection made with `adb tcpip`/`adb connect` is `<address>:<port>`. It is kept as is, with only the wireless
 *   marker appended
 */
internal fun wirelessLabel(serial: String): String? {
    MDNS_SERIAL.matchEntire(serial)?.let { return "${it.groupValues[1]}, 무선" }
    if (TCP_SERIAL.matches(serial)) return "$serial, 무선"
    return null
}

private val MDNS_SERIAL = Regex("""adb-(.+)-[^-]+\._adb-tls-connect\._tcp\.?""")
private val TCP_SERIAL = Regex("""[\w.\-\[\]:]+:\d+""")

enum class DeviceState {
    /** Connected normally (`device`). */
    Online,

    /** The device has not yet allowed USB debugging from this PC. */
    Unauthorized,

    Offline,

    /** The PC lacks USB access permission (usually Linux udev rules). */
    NoPermissions,

    Unknown,
}

/** An adb call failed. */
sealed class AdbException(message: String) : Exception(message) {
    /** The adb executable was not found. */
    class NotFound : AdbException("adb를 찾지 못했다")

    /** adb failed or its output could not be parsed. [message] holds what adb reported. */
    class CommandFailed(message: String) : AdbException(message)
}

/** The adb features the Host uses. Tests replace it with a fake to verify connection logic without a device. */
interface Adb {
    /** @throws AdbException */
    suspend fun devices(): List<Device>

    /**
     * Names of the abstract sockets waiting for connections on device [serial] (without the leading `@`).
     *
     * @throws AdbException
     */
    suspend fun listeningSockets(serial: String): List<String>

    /**
     * Connects a free TCP port on the PC to the device's abstract socket [socketName] and returns that port.
     *
     * @throws AdbException
     */
    suspend fun forward(serial: String, socketName: String): Int

    /** @throws AdbException */
    suspend fun removeForward(serial: String, port: Int)

    /**
     * Removes all forwards to the abstract socket [socketName] on device [serial]. Used to clean up forwards whose port
     * is unknown (cancelled while being created, before the port was received). Forwards to other devices or other
     * sockets are left alone.
     *
     * @throws AdbException
     */
    suspend fun removeForwards(serial: String, socketName: String)

    /**
     * Stops app [packageName] of Android user [userId] on device [serial] and starts its launcher activity again.
     *
     * @throws AdbException
     */
    suspend fun restartApp(serial: String, packageName: String, userId: Int)
}

/**
 * An [Adb] that runs adb through a [CommandRunner].
 *
 * The adb location is looked up again with [locate] on every call, so if the user installs adb while the Host is
 * running, it carries on without a restart.
 */
class AdbClient(
    private val locate: () -> Path?,
    private val runner: CommandRunner,
) : Adb {
    override suspend fun devices(): List<Device> = parseDevices(adb("devices", "-l"))

    override suspend fun listeningSockets(serial: String): List<String> =
        parseListeningSockets(adb("-s", serial, "shell", "cat", "/proc/net/unix"))

    override suspend fun forward(serial: String, socketName: String): Int {
        val output = adb("-s", serial, "forward", "tcp:0", "localabstract:$socketName")
        return output.trim().toIntOrNull()
            ?: throw AdbException.CommandFailed("adb forward가 포트 번호 대신 다른 것을 출력했다: ${output.trim()}")
    }

    override suspend fun removeForward(serial: String, port: Int) {
        adb("-s", serial, "forward", "--remove", "tcp:$port")
    }

    override suspend fun removeForwards(serial: String, socketName: String) {
        val remote = "localabstract:$socketName"
        parseForwards(adb("forward", "--list"))
            .filter { it.serial == serial && it.remote == remote }
            .forEach { removeForward(serial, it.port) }
    }

    override suspend fun restartApp(serial: String, packageName: String, userId: Int) {
        val user = userId.toString()
        adb("-s", serial, "shell", "am", "force-stop", "--user", user, packageName)
        // An implicit launcher intent skips a force-stopped app, so the launcher activity is looked up and started by name.
        val resolved = adb(
            "-s", serial, "shell", "cmd", "package", "resolve-activity", "--brief", "--user", user,
            "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", packageName,
        )
        val component = parseLauncherActivity(resolved, packageName)
            ?: throw AdbException.CommandFailed("$packageName 의 시작 화면(런처 액티비티)을 찾지 못했다: ${resolved.trim()}")
        val started = adb("-s", serial, "shell", "am", "start", "--user", user, "-n", component)
        // Older devices exit with 0 even when the activity did not start.
        started.lines().firstOrNull { it.trim().startsWith("Error") }?.let { throw AdbException.CommandFailed(it.trim()) }
    }

    private suspend fun adb(vararg args: String): String {
        val path = locate() ?: throw AdbException.NotFound()
        val result = try {
            runner.run(listOf(path.toString()) + args)
        } catch (e: IOException) {
            throw AdbException.CommandFailed("adb를 실행하지 못했다: ${e.message}")
        }
        if (result.exitCode != 0) {
            val detail = result.stderr.trim().ifEmpty { result.stdout.trim() }.ifEmpty { "종료 코드 ${result.exitCode}" }
            throw AdbException.CommandFailed(detail)
        }
        return result.stdout
    }
}

/**
 * Reads the names of listening abstract sockets from the device's `/proc/net/unix`. This is the same way Chrome
 * DevTools finds browsers on a device.
 *
 * ```
 * Num       RefCount Protocol Flags    Type St Inode Path
 * 0000000000000000: 00000002 00000000 00010000 0001 01 8926025 @artemis_com.example.app_0
 * 0000000000000000: 00000003 00000000 00000000 0001 03 8926100 @artemis_com.example.app_0
 * ```
 *
 * A line with `__SO_ACCEPTCON` (0x10000) set in `Flags` is a listening socket. A connected socket with the same name
 * (second line) is excluded. Abstract names start with `@`. Lines without a path or that cannot be parsed are skipped.
 */
internal fun parseListeningSockets(output: String): List<String> = output.lineSequence()
    .mapNotNull { line ->
        val tokens = line.trim().split(Regex("\\s+"))
        if (tokens.size < 8 || !tokens[0].endsWith(":")) return@mapNotNull null
        val flags = tokens[3].toLongOrNull(16) ?: return@mapNotNull null
        val path = tokens[7]
        path.removePrefix("@").takeIf { flags and SO_ACCEPTCON != 0L && path.startsWith("@") && path.length > 1 }
    }
    .distinct()
    .toList()

/** The bit in `/proc/net/unix` `Flags` that marks a listening socket. */
private const val SO_ACCEPTCON = 0x10000L

/** One line of `adb forward --list`. Holds only forwards whose PC side is a TCP port. */
internal data class Forward(val serial: String, val port: Int, val remote: String)

/**
 * Parses the output of `adb forward --list`. Each line is `<serial> tcp:<port> <device side>`. Lines that cannot be
 * parsed are skipped.
 *
 * ```
 * R58M123 tcp:55065 localabstract:artemis
 * emulator-5554 tcp:9222 localabstract:chrome_devtools_remote
 * ```
 */
internal fun parseForwards(output: String): List<Forward> = output.lines().mapNotNull { line ->
    val tokens = line.trim().split(Regex("\\s+"))
    if (tokens.size != 3) return@mapNotNull null
    val port = tokens[1].removePrefix("tcp:").takeIf { tokens[1].startsWith("tcp:") }?.toIntOrNull() ?: return@mapNotNull null
    Forward(tokens[0], port, tokens[2])
}

/**
 * Parses the output of `adb devices -l`.
 *
 * ```
 * List of devices attached
 * emulator-5554          device product:sdk_gphone64 model:sdk_gphone64_arm64 device:emu64a transport_id:1
 * R58M123                unauthorized usb:1-1 transport_id:3
 * ```
 *
 * When the adb server has just started, `* daemon …` lines may appear before the header, so only lines after the
 * header are read.
 */
internal fun parseDevices(output: String): List<Device> {
    val lines = output.lines()
    val header = lines.indexOfFirst { it.trim().startsWith("List of devices attached") }
    if (header < 0) throw AdbException.CommandFailed("adb devices의 출력을 해석할 수 없다: ${output.trim()}")
    return lines.drop(header + 1)
        .map { it.trim() }
        .filter { it.isNotEmpty() && !it.startsWith("*") }
        .mapNotNull { line ->
            val tokens = line.split(Regex("\\s+"))
            if (tokens.size < 2) return@mapNotNull null
            val state = when (tokens[1]) {
                "device" -> DeviceState.Online
                "unauthorized" -> DeviceState.Unauthorized
                "offline" -> DeviceState.Offline
                "no" -> if (tokens.getOrNull(2)?.startsWith("permissions") == true) DeviceState.NoPermissions else DeviceState.Unknown
                else -> DeviceState.Unknown
            }
            val model = tokens.firstOrNull { it.startsWith("model:") }?.removePrefix("model:")?.replace('_', ' ')
            Device(tokens[0], state, model)
        }
}

/**
 * The launcher activity of [packageName] from the output of `cmd package resolve-activity --brief`: the last line, a
 * component name such as `com.example.app/.MainActivity`. `null` if none was found ("No activity found").
 *
 * ```
 * priority=0 preferredOrder=0 match=0x108000 specificIndex=-1 isDefault=false
 * com.example.app/.MainActivity
 * ```
 */
internal fun parseLauncherActivity(output: String, packageName: String): String? =
    output.lines().map { it.trim() }.lastOrNull { it.startsWith("$packageName/") }
