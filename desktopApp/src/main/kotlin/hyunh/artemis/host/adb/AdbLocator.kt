package hyunh.artemis.host.adb

import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

enum class HostOs { MacOs, Windows, Linux }

/**
 * adb 실행 파일을 찾는다. `ANDROID_HOME` → `ANDROID_SDK_ROOT` → `PATH` → OS별 Android Studio 기본 SDK
 * 위치 순서로 본다.
 *
 * 기본 위치는 마지막 후보다. 사용자가 환경변수나 `PATH`로 직접 정한 adb가 늘 이긴다. 기본 위치가 필요한
 * 이유는, macOS에서 Finder로 실행한 앱은 셸의 `PATH`·`ANDROID_HOME`을 물려받지 않기 때문이다.
 *
 * 환경과 파일 검사를 주입받으므로 실제 파일 시스템 없이 테스트할 수 있다.
 */
class AdbLocator(
    private val environment: Map<String, String>,
    private val os: HostOs,
    private val userHome: String,
    private val isExecutable: (Path) -> Boolean = { Files.isRegularFile(it) && Files.isExecutable(it) },
) {
    private val isWindows = os == HostOs.Windows
    private val executableName = if (isWindows) "adb.exe" else "adb"

    /** 찾아볼 경로를 우선순위대로 돌려준다. */
    fun candidates(): List<Path> = buildList {
        for (sdkVariable in SDK_VARIABLES) {
            val sdk = env(sdkVariable)?.takeIf { it.isNotBlank() } ?: continue
            pathOrNull(sdk, "platform-tools", executableName)?.let(::add)
        }
        val pathSeparator = if (isWindows) ';' else ':'
        env("PATH").orEmpty().split(pathSeparator)
            .filter { it.isNotBlank() }
            .forEach { directory -> pathOrNull(directory.trim().removeSurrounding("\""), executableName)?.let(::add) }
        defaultSdk()?.let { sdk -> pathOrNull(sdk, "platform-tools", executableName)?.let(::add) }
    }

    /** 처음으로 실행할 수 있는 adb 경로. 어디에도 없으면 `null`. */
    fun locate(): Path? = candidates().firstOrNull(isExecutable)

    /** Android Studio가 SDK를 설치하는 기본 위치. 알 수 없으면 `null`. */
    private fun defaultSdk(): String? = when (os) {
        HostOs.MacOs -> userHome.takeIf { it.isNotBlank() }?.let { "$it/Library/Android/sdk" }
        HostOs.Linux -> userHome.takeIf { it.isNotBlank() }?.let { "$it/Android/Sdk" }
        HostOs.Windows -> env("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let { """$it\Android\Sdk""" }
    }

    // Windows의 환경변수 이름은 대소문자를 가리지 않는다 (예: `Path`).
    private fun env(name: String): String? =
        environment[name] ?: if (isWindows) environment.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value else null

    private fun pathOrNull(first: String, vararg more: String): Path? = try {
        Path.of(first, *more)
    } catch (_: InvalidPathException) {
        null
    }

    companion object {
        /** 찾아보는 SDK 위치 환경변수. 실패 메시지에서도 쓴다. */
        val SDK_VARIABLES = listOf("ANDROID_HOME", "ANDROID_SDK_ROOT")

        /** 실패 메시지에 보일 OS별 기본 SDK 위치. */
        const val DEFAULT_SDK_DESCRIPTION = "Android Studio 기본 SDK 위치"

        /** 이 프로세스의 환경으로 찾는다. */
        fun system(): AdbLocator {
            val osName = System.getProperty("os.name").orEmpty()
            val os = when {
                osName.startsWith("Windows", ignoreCase = true) -> HostOs.Windows
                osName.startsWith("Mac", ignoreCase = true) -> HostOs.MacOs
                else -> HostOs.Linux
            }
            return AdbLocator(System.getenv(), os, System.getProperty("user.home").orEmpty())
        }
    }
}
