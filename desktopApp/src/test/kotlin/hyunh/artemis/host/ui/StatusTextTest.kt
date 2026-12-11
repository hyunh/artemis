package hyunh.artemis.host.ui

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.SocketName
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.connection.ConnectionProblem
import hyunh.artemis.host.connection.ConnectionState
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class StatusTextTest {
    private val device = Device("emulator-5554", DeviceState.Online, "Pixel")
    private val app = AppInfo("com.example.app", "2.3.4", 20304, "0.1.0")

    private val allProblems = listOf(
        ConnectionProblem.AdbNotFound,
        ConnectionProblem.AdbFailed("cannot connect to daemon"),
        ConnectionProblem.NoDevice,
        ConnectionProblem.DeviceUnauthorized(device.copy(state = DeviceState.Unauthorized)),
        ConnectionProblem.DeviceUnavailable(device.copy(state = DeviceState.Offline)),
        ConnectionProblem.DeviceUnavailable(device.copy(state = DeviceState.NoPermissions)),
        ConnectionProblem.DeviceSelectionRequired,
        ConnectionProblem.SelectedDeviceMissing("R58M123"),
        ConnectionProblem.ConnectFailed("Connection refused"),
        ConnectionProblem.AppNotRunning,
        ConnectionProblem.AppSelectionRequired,
        ConnectionProblem.SelectedAppMissing(SocketName("com.example.app", 95)),
        ConnectionProblem.VersionMismatch(1, 2),
        ConnectionProblem.HandshakeTimeout,
        ConnectionProblem.HeartbeatTimeout,
        ConnectionProblem.ConnectionClosed,
        ConnectionProblem.ProtocolError("bad frame"),
        ConnectionProblem.Unexpected("boom"),
    )

    private val en = EnglishStrings

    @Test
    fun `FR-CON-06 the app list distinguishes user spaces of the same app and is selectable with at least one app`() {
        assertEquals("com.example.app · user 95", en.app(SocketName("com.example.app", 95)))
        assertFalse(showsAppPicker(emptyList()))
        assertTrue(showsAppPicker(listOf(SocketName("com.example.app", 0))))
        val missing = en.problem(ConnectionProblem.SelectedAppMissing(SocketName("com.example.app", 95)))
        assertTrue("user 95" in missing.cause, missing.cause)
    }

    @Test
    fun `NFR-USE-02 an unresponsive app first explains it may be frozen in the background and what to do`() {
        for (problem in listOf(ConnectionProblem.HandshakeTimeout, ConnectionProblem.HeartbeatTimeout)) {
            val action = en.problem(problem).action
            assertTrue(action.startsWith("When the app is in the background") && "Bring the app to the foreground" in action, "$problem: $action")
        }
    }

    @Test
    fun `NFR-USE-02 every connection failure gives a cause and next step`() {
        for (strings in Language.entries.map { it.strings }) {
            allProblems.forEach { problem ->
                val message = strings.problem(problem)
                assertTrue(message.cause.isNotBlank() && message.action.isNotBlank(), "message for $problem is empty in $strings")
            }
        }
    }

    @Test
    fun `NFR-USE-02 adb not installed tells where it looked and how to install`() {
        val message = en.problem(ConnectionProblem.AdbNotFound)
        assertContains(message.cause, "ANDROID_HOME")
        assertContains(message.cause, "PATH")
        assertContains(message.cause, "default Android Studio SDK location")
        assertContains(message.action, "Platform-Tools")
    }

    @Test
    fun `NFR-USE-02 no device says to enable USB debugging and awaiting authorization says to allow it on the device`() {
        assertContains(en.problem(ConnectionProblem.NoDevice).action, "USB debugging")
        val unauthorized = en.problem(ConnectionProblem.DeviceUnauthorized(device.copy(state = DeviceState.Unauthorized)))
        assertContains(unauthorized.cause, device.serial)
        assertContains(unauthorized.action, "Allow")
    }

    @Test
    fun `NFR-USE-02 when the app is not running rather than the device being broken it says to run the app`() {
        assertContains(en.problem(ConnectionProblem.AppNotRunning).action, "Run the debug build")
    }

    @Test
    fun `FR-CON-03 version mismatch shows both versions and which side to upgrade`() {
        val appNewer = en.problem(ConnectionProblem.VersionMismatch(hostVersion = 1, appVersion = 2))
        assertContains(appNewer.cause, "Host: 1")
        assertContains(appNewer.cause, "app SDK: 2")
        assertContains(appNewer.action, "Update the Host")

        val hostNewer = en.problem(ConnectionProblem.VersionMismatch(hostVersion = 3, appVersion = 2))
        assertContains(hostNewer.action, "SDK")
        assertNotEquals(appNewer.action, hostNewer.action)
    }

    @Test
    fun `FR-CON-04 FR-CON-09 the four states have distinct names and app not running is not shown as connected`() {
        val states = listOf(
            ConnectionState.Waiting(null),
            ConnectionState.Connected(device, app),
            ConnectionState.Disconnected(device, app, ConnectionProblem.ConnectionClosed),
            ConnectionState.Reconnecting(device, app, ConnectionProblem.AppNotRunning),
        )
        assertEquals(listOf("Waiting", "Connected", "Disconnected", "Reconnecting"), states.map(en::state))
        assertEquals(listOf("연결 대기", "연결됨", "끊김", "재연결 중"), states.map(KoreanStrings::state))
        assertNotEquals("Connected", en.state(ConnectionState.Waiting(ConnectionProblem.AppNotRunning)))
    }

    @Test
    fun `FR-CON-06 shows the picker so another device can be chosen even when the chosen one is unplugged and one remains`() {
        assertTrue(showsDevicePicker(listOf(device)), "without a menu when one device remains, there is no way out of waiting for the chosen device")
        assertTrue(showsDevicePicker(listOf(device, device.copy(serial = "R58M123"))))
        assertEquals(false, showsDevicePicker(emptyList()))
    }

    @Test
    fun `FR-GUI-02 app info contains package name, app version and SDK version`() {
        val connected = ConnectionState.Connected(device, app)
        assertEquals(app, connected.app)
        assertEquals("2.3.4 (20304)", en.versionText(app))
        // An app without versionName shows just the code in a recognizable way.
        assertEquals("version code 0", en.versionText(app.copy(versionName = "", versionCode = 0)))
        assertEquals("version code 7", en.versionText(app.copy(versionName = "  ").copy(versionCode = 7)))
        assertEquals("Pixel (emulator-5554)", en.deviceName(device))
        assertEquals("Pixel (emulator-5554) — offline", en.menuLabel(device.copy(state = DeviceState.Offline)))
    }

    @Test
    fun `FR-CON-06 a wirelessly connected device shows its serial and wireless marker instead of the long adb name`() {
        val mdns = Device("adb-R3CX109Q4XK-kzoIWY._adb-tls-connect._tcp", DeviceState.Online, "SM S926N")
        assertEquals("SM S926N (R3CX109Q4XK, wireless)", en.deviceName(mdns))
        assertEquals("SM S926N (192.168.35.92:5555, wireless)", en.deviceName(mdns.copy(serial = "192.168.35.92:5555")))
        assertEquals("R3CX109Q4XK, wireless", en.deviceName(mdns.copy(model = null)))
        assertEquals("SM S926N (R3CX109Q4XK, 무선)", KoreanStrings.deviceName(mdns))
        // USB and emulator serials are unchanged.
        assertEquals("SM S926N (R3CX109Q4XK)", en.deviceName(mdns.copy(serial = "R3CX109Q4XK")))
        assertEquals("emulator-5554", en.deviceName(Device("emulator-5554", DeviceState.Online)))
    }
}
