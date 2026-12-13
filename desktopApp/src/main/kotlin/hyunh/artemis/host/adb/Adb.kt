package hyunh.artemis.host.adb

import java.io.IOException
import java.nio.file.Path

/** One device as reported by `adb devices`. */
data class Device(val serial: String, val state: DeviceState, val model: String? = null) {
    /**
     * The short id to show if this is a wireless adb connection; otherwise `null`.
     *
     * - Wireless debugging (Android 11+) uses an mDNS name as the serial:
     *   `adb-<device serial>-<random chars>._adb-tls-connect._tcp`. Only the device serial is kept
     * - A connection made with `adb tcpip`/`adb connect` is `<address>:<port>`. It is kept as is
     */
    val wirelessId: String?
        get() {
            MDNS_SERIAL.matchEntire(serial)?.let { return it.groupValues[1] }
            if (TCP_SERIAL.matches(serial)) return serial
            return null
        }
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
    class NotFound : AdbException("adb not found")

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

    /**
     * What the framework reports about the SQLite databases each running process of app [packageName] of Android user
     * [userId] holds (`dumpsys dbinfo`, one process at a time). Processes of other users are left out.
     *
     * @throws AdbException
     */
    suspend fun databaseInfo(serial: String, packageName: String, userId: Int): DatabaseInfoDump =
        throw AdbException.CommandFailed("Reading database info is not supported")
}

/** A running process of an app. */
data class AppProcess(val pid: Int, val name: String)

/**
 * The raw output of `dumpsys dbinfo` for each of [processes], one after another.
 *
 * @property output a `** Database info for pid N [name] **` section per process that could be dumped
 */
data class DatabaseInfoDump(val processes: List<AppProcess>, val output: String)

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
            ?: throw AdbException.CommandFailed("adb forward printed something other than a port number: ${output.trim()}")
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
            ?: throw AdbException.CommandFailed("Could not find the launcher activity of $packageName: ${resolved.trim()}")
        val started = adb("-s", serial, "shell", "am", "start", "--user", user, "-n", component)
        // Older devices exit with 0 even when the activity did not start.
        started.lines().firstOrNull { it.trim().startsWith("Error") }?.let { throw AdbException.CommandFailed(it.trim()) }
    }

    override suspend fun databaseInfo(serial: String, packageName: String, userId: Int): DatabaseInfoDump {
        val processes = parseAppProcesses(adb("-s", serial, "shell", "ps", "-A", "-o", "PID=,USER=,NAME="), packageName, userId)
        if (processes.isEmpty()) return DatabaseInfoDump(processes, "")
        // By pid: by name, dumpsys would also take the same app's processes of other users. One shell for all of them.
        val command = processes.joinToString("; ") { "dumpsys dbinfo ${it.pid}" }
        return DatabaseInfoDump(processes, adb("-s", serial, "shell", command))
    }

    private suspend fun adb(vararg args: String): String {
        val path = locate() ?: throw AdbException.NotFound()
        val result = try {
            runner.run(listOf(path.toString()) + args)
        } catch (e: IOException) {
            throw AdbException.CommandFailed("Could not run adb: ${e.message}")
        }
        if (result.exitCode != 0) {
            val detail = result.stderr.trim().ifEmpty { result.stdout.trim() }.ifEmpty { "exit code ${result.exitCode}" }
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
    if (header < 0) throw AdbException.CommandFailed("Cannot parse the output of adb devices: ${output.trim()}")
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

/**
 * The processes of app [packageName] running as Android user [userId], from `ps -A -o PID=,USER=,NAME=`. The main
 * process is named after the package, the others `<package>:<name>`. Isolated processes (`u0_i2`) cannot open the app's
 * files and are left out.
 *
 * ```
 * 15398 u0_a35       com.example
 * 15420 u0_a35       com.example:sync
 * 16002 u95_a35      com.example
 * ```
 */
internal fun parseAppProcesses(output: String, packageName: String, userId: Int): List<AppProcess> {
    val user = Regex("""u${userId}_a\d+""")
    return output.lines().mapNotNull { line ->
        val tokens = line.trim().split(Regex("\\s+"))
        if (tokens.size < 3) return@mapNotNull null
        val pid = tokens[0].toIntOrNull() ?: return@mapNotNull null
        val name = tokens[2]
        if (!user.matches(tokens[1]) || (name != packageName && !name.startsWith("$packageName:"))) return@mapNotNull null
        AppProcess(pid, name)
    }
}
