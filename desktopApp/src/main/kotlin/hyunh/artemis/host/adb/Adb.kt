package hyunh.artemis.host.adb

import java.io.IOException
import java.nio.file.Path

/** `adb devices`가 보고하는 기기 하나. */
data class Device(val serial: String, val state: DeviceState, val model: String? = null) {
    /** 화면에 보일 이름. 모델명을 알면 함께 쓴다. 무선 연결은 긴 serial 대신 기기 serial과 "무선"을 보인다. */
    val displayName: String
        get() {
            val id = wirelessLabel(serial) ?: serial
            return model?.let { "$it ($id)" } ?: id
        }
}

/**
 * 무선 adb 연결의 serial이면 보일 이름. 아니면 `null`.
 *
 * - 무선 디버깅(Android 11+)은 mDNS 이름을 serial로 쓴다: `adb-<기기 serial>-<임의 문자>._adb-tls-connect._tcp`.
 *   기기 serial만 남긴다
 * - `adb tcpip`/`adb connect`로 붙인 연결은 `<주소>:<포트>`다. 그대로 두고 무선임만 덧붙인다
 */
internal fun wirelessLabel(serial: String): String? {
    MDNS_SERIAL.matchEntire(serial)?.let { return "${it.groupValues[1]}, 무선" }
    if (TCP_SERIAL.matches(serial)) return "$serial, 무선"
    return null
}

private val MDNS_SERIAL = Regex("""adb-(.+)-[^-]+\._adb-tls-connect\._tcp\.?""")
private val TCP_SERIAL = Regex("""[\w.\-\[\]:]+:\d+""")

enum class DeviceState {
    /** 정상 연결 (`device`). */
    Online,

    /** 기기에서 이 PC의 USB 디버깅을 아직 허용하지 않았다. */
    Unauthorized,

    Offline,

    /** PC 쪽 USB 접근 권한이 없다 (주로 Linux udev 규칙). */
    NoPermissions,

    Unknown,
}

/** adb 호출 실패. */
sealed class AdbException(message: String) : Exception(message) {
    /** adb 실행 파일을 찾지 못했다. */
    class NotFound : AdbException("adb를 찾지 못했다")

    /** adb가 실패했거나 출력을 해석할 수 없다. [message]에 adb가 남긴 내용을 담는다. */
    class CommandFailed(message: String) : AdbException(message)
}

/** Host가 쓰는 adb 기능. 테스트에서 가짜로 바꿔 기기 없이 연결 로직을 검증한다. */
interface Adb {
    /** @throws AdbException */
    suspend fun devices(): List<Device>

    /**
     * [serial] 기기에서 접속을 기다리고 있는 abstract 소켓의 이름들(앞의 `@` 없이).
     *
     * @throws AdbException
     */
    suspend fun listeningSockets(serial: String): List<String>

    /**
     * PC의 빈 TCP 포트를 기기의 abstract 소켓 [socketName]에 잇고 그 포트를 돌려준다.
     *
     * @throws AdbException
     */
    suspend fun forward(serial: String, socketName: String): Int

    /** @throws AdbException */
    suspend fun removeForward(serial: String, port: Int)

    /**
     * [serial] 기기의 abstract 소켓 [socketName]으로 가는 포워드를 모두 지운다. 포트를 모르는 포워드(만들다 취소되어
     * 포트를 받지 못한 것)를 치울 때 쓴다. 다른 기기나 다른 소켓으로 가는 포워드는 건드리지 않는다.
     *
     * @throws AdbException
     */
    suspend fun removeForwards(serial: String, socketName: String)
}

/**
 * [CommandRunner]로 adb를 실행하는 [Adb].
 *
 * adb 위치는 호출할 때마다 [locate]로 다시 찾는다. Host가 떠 있는 동안 사용자가 adb를 설치해도
 * 재시작 없이 이어진다.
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
 * 기기의 `/proc/net/unix`에서 접속을 기다리는(listen) abstract 소켓의 이름을 읽는다. Chrome DevTools가 기기의 브라우저를
 * 찾는 방식과 같다.
 *
 * ```
 * Num       RefCount Protocol Flags    Type St Inode Path
 * 0000000000000000: 00000002 00000000 00010000 0001 01 8926025 @artemis_com.example.app_0
 * 0000000000000000: 00000003 00000000 00000000 0001 03 8926100 @artemis_com.example.app_0
 * ```
 *
 * `Flags`의 `__SO_ACCEPTCON`(0x10000)이 켜진 줄이 listen 중인 소켓이다. 같은 이름의 접속된 소켓(둘째 줄)은 뺀다.
 * abstract 이름은 `@`로 시작한다. 경로가 없거나 해석할 수 없는 줄은 건너뛴다.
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

/** `/proc/net/unix`의 `Flags`에서 listen 중임을 뜻하는 비트. */
private const val SO_ACCEPTCON = 0x10000L

/** `adb forward --list`의 한 줄. PC 쪽이 TCP 포트인 것만 담는다. */
internal data class Forward(val serial: String, val port: Int, val remote: String)

/**
 * `adb forward --list`의 출력을 해석한다. 한 줄이 `<serial> tcp:<port> <기기 쪽>`이다. 해석할 수 없는 줄은 건너뛴다.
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
 * `adb devices -l`의 출력을 해석한다.
 *
 * ```
 * List of devices attached
 * emulator-5554          device product:sdk_gphone64 model:sdk_gphone64_arm64 device:emu64a transport_id:1
 * R58M123                unauthorized usb:1-1 transport_id:3
 * ```
 *
 * adb 서버가 막 시작될 때 머리줄 앞에 `* daemon …` 줄이 섞일 수 있어, 머리줄 뒤만 읽는다.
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
