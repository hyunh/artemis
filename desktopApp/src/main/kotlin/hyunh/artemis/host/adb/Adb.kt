package hyunh.artemis.host.adb

import java.io.IOException
import java.nio.file.Path

/** `adb devices`가 보고하는 기기 하나. */
data class Device(val serial: String, val state: DeviceState, val model: String? = null) {
    /** 화면에 보일 이름. 모델명을 알면 함께 쓴다. */
    val displayName: String get() = model?.let { "$it ($serial)" } ?: serial
}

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
     * PC의 빈 TCP 포트를 기기의 abstract 소켓 [socketName]에 잇고 그 포트를 돌려준다.
     *
     * @throws AdbException
     */
    suspend fun forward(serial: String, socketName: String): Int

    /** @throws AdbException */
    suspend fun removeForward(serial: String, port: Int)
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

    override suspend fun forward(serial: String, socketName: String): Int {
        val output = adb("-s", serial, "forward", "tcp:0", "localabstract:$socketName")
        return output.trim().toIntOrNull()
            ?: throw AdbException.CommandFailed("adb forward가 포트 번호 대신 다른 것을 출력했다: ${output.trim()}")
    }

    override suspend fun removeForward(serial: String, port: Int) {
        adb("-s", serial, "forward", "--remove", "tcp:$port")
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
