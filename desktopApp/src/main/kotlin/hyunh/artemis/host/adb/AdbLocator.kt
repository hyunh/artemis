package hyunh.artemis.host.adb

import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

enum class HostOs { MacOs, Windows, Linux }

/**
 * Finds the adb executable. Looks in `ANDROID_HOME` → `ANDROID_SDK_ROOT` → `PATH` → the OS-specific default
 * Android Studio SDK location, in that order.
 *
 * The default location is the last candidate, so an adb the user chose via environment variables or `PATH` always
 * wins. The default location is needed because on macOS an app launched from Finder does not inherit the shell's
 * `PATH` or `ANDROID_HOME`.
 *
 * The environment and the file check are injected, so it can be tested without a real file system.
 */
class AdbLocator(
    private val environment: Map<String, String>,
    private val os: HostOs,
    private val userHome: String,
    private val isExecutable: (Path) -> Boolean = { Files.isRegularFile(it) && Files.isExecutable(it) },
) {
    private val isWindows = os == HostOs.Windows
    private val executableName = if (isWindows) "adb.exe" else "adb"

    /** Returns the paths to check, in priority order. */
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

    /** The first executable adb path, or `null` if there is none. */
    fun locate(): Path? = candidates().firstOrNull(isExecutable)

    /** The default location where Android Studio installs the SDK, or `null` if unknown. */
    private fun defaultSdk(): String? = when (os) {
        HostOs.MacOs -> userHome.takeIf { it.isNotBlank() }?.let { "$it/Library/Android/sdk" }
        HostOs.Linux -> userHome.takeIf { it.isNotBlank() }?.let { "$it/Android/Sdk" }
        HostOs.Windows -> env("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let { """$it\Android\Sdk""" }
    }

    // Environment variable names on Windows are case-insensitive (e.g. `Path`).
    private fun env(name: String): String? =
        environment[name] ?: if (isWindows) environment.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value else null

    private fun pathOrNull(first: String, vararg more: String): Path? = try {
        Path.of(first, *more)
    } catch (_: InvalidPathException) {
        null
    }

    companion object {
        /** Environment variables checked for the SDK location. Also used in the failure message. */
        val SDK_VARIABLES = listOf("ANDROID_HOME", "ANDROID_SDK_ROOT")

        /** The OS-specific default SDK location, as shown in the failure message. */
        const val DEFAULT_SDK_DESCRIPTION = "Android Studio 기본 SDK 위치"

        /** Locates adb using this process's environment. */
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
