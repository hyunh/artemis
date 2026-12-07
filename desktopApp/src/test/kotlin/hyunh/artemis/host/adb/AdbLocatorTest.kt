package hyunh.artemis.host.adb

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AdbLocatorTest {
    private fun locator(
        env: Map<String, String>,
        existing: Set<Path>,
        os: HostOs = HostOs.Linux,
        userHome: String = "",
    ) = AdbLocator(env, os, userHome, isExecutable = { it in existing })

    @Test
    fun `FR-CON-01 looks for adb in ANDROID_HOME, ANDROID_SDK_ROOT, PATH order`() {
        val env = mapOf(
            "ANDROID_HOME" to "/sdk/home",
            "ANDROID_SDK_ROOT" to "/sdk/root",
            "PATH" to "/usr/bin:/opt/tools",
        )
        val home = Path.of("/sdk/home/platform-tools/adb")
        val root = Path.of("/sdk/root/platform-tools/adb")
        val onPath = Path.of("/opt/tools/adb")

        assertEquals(
            listOf(home, root, Path.of("/usr/bin/adb"), onPath),
            locator(env, emptySet()).candidates(),
        )
        assertEquals(home, locator(env, setOf(home, root, onPath)).locate())
        assertEquals(root, locator(env, setOf(root, onPath)).locate())
        assertEquals(onPath, locator(env, setOf(onPath)).locate())
    }

    @Test
    fun `FR-CON-01 skips empty environment variables`() {
        val env = mapOf("ANDROID_HOME" to "", "PATH" to "::/opt/tools")
        assertEquals(listOf(Path.of("/opt/tools/adb")), locator(env, emptySet()).candidates())
    }

    @Test
    fun `FR-CON-01 on Windows uses the exe extension, semicolon-separated PATH and case-insensitive names`() {
        val env = mapOf("Path" to """C:\tools;"C:\Program Files\adb"""")
        assertEquals(
            listOf(Path.of("""C:\tools""", "adb.exe"), Path.of("""C:\Program Files\adb""", "adb.exe")),
            locator(env, emptySet(), os = HostOs.Windows).candidates(),
        )
    }

    @Test
    fun `FR-CON-01 checks the OS-specific default Android Studio SDK location last when not in the environment`() {
        val env = mapOf("PATH" to "/usr/bin")
        val mac = Path.of("/Users/dev/Library/Android/sdk/platform-tools/adb")
        assertEquals(
            listOf(Path.of("/usr/bin/adb"), mac),
            locator(env, emptySet(), HostOs.MacOs, "/Users/dev").candidates(),
        )
        assertEquals(mac, locator(env, setOf(mac), HostOs.MacOs, "/Users/dev").locate())

        val linux = Path.of("/home/dev/Android/Sdk/platform-tools/adb")
        assertEquals(linux, locator(env, setOf(linux), HostOs.Linux, "/home/dev").locate())

        val localAppData = """C:\Users\dev\AppData\Local"""
        val windows = Path.of("""$localAppData\Android\Sdk""", "platform-tools", "adb.exe")
        assertEquals(
            windows,
            locator(mapOf("LOCALAPPDATA" to localAppData), setOf(windows), HostOs.Windows, """C:\Users\dev""").locate(),
        )
    }

    @Test
    fun `FR-CON-01 adb set via environment variables or PATH wins over the default SDK location`() {
        val explicit = Path.of("/opt/sdk/platform-tools/adb")
        val onPath = Path.of("/opt/tools/adb")
        val default = Path.of("/Users/dev/Library/Android/sdk/platform-tools/adb")

        val withHome = mapOf("ANDROID_HOME" to "/opt/sdk")
        assertEquals(explicit, locator(withHome, setOf(explicit, default), HostOs.MacOs, "/Users/dev").locate())

        val withPath = mapOf("PATH" to "/opt/tools")
        assertEquals(onPath, locator(withPath, setOf(onPath, default), HostOs.MacOs, "/Users/dev").locate())
    }

    @Test
    fun `NFR-USE-02 reports not found when adb is nowhere`() {
        val env = mapOf("ANDROID_HOME" to "/sdk", "PATH" to "/usr/bin")
        assertNull(locator(env, emptySet(), HostOs.MacOs, "/Users/dev").locate())
    }
}
