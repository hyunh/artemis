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

    @Test
    fun `FR-CON-06 the app list distinguishes user spaces of the same app and is selectable with at least one app`() {
        assertEquals("com.example.app · 사용자 95", SocketName("com.example.app", 95).label)
        assertFalse(showsAppPicker(emptyList()))
        assertTrue(showsAppPicker(listOf(SocketName("com.example.app", 0))))
        val missing = ConnectionProblem.SelectedAppMissing(SocketName("com.example.app", 95)).toMessage()
        assertTrue("사용자 95" in missing.cause, missing.cause)
    }

    @Test
    fun `NFR-USE-02 an unresponsive app first explains it may be frozen in the background and what to do`() {
        for (problem in listOf(ConnectionProblem.HandshakeTimeout, ConnectionProblem.HeartbeatTimeout)) {
            val action = problem.toMessage().action
            assertTrue(action.startsWith("앱이 백그라운드에 있으면") && "화면에 띄우세요" in action, "$problem: $action")
        }
    }

    @Test
    fun `NFR-USE-02 every connection failure gives a cause and next step`() {
        allProblems.forEach { problem ->
            val message = problem.toMessage()
            assertTrue(message.cause.isNotBlank() && message.action.isNotBlank(), "message for $problem is empty")
        }
    }

    @Test
    fun `NFR-USE-02 adb not installed tells where it looked and how to install`() {
        val message = ConnectionProblem.AdbNotFound.toMessage()
        assertContains(message.cause, "ANDROID_HOME")
        assertContains(message.cause, "PATH")
        assertContains(message.cause, "기본 SDK 위치")
        assertContains(message.action, "Platform-Tools")
    }

    @Test
    fun `NFR-USE-02 no device says to enable USB debugging and awaiting authorization says to allow it on the device`() {
        assertContains(ConnectionProblem.NoDevice.toMessage().action, "USB 디버깅")
        val unauthorized = ConnectionProblem.DeviceUnauthorized(device.copy(state = DeviceState.Unauthorized)).toMessage()
        assertContains(unauthorized.cause, device.serial)
        assertContains(unauthorized.action, "허용")
    }

    @Test
    fun `NFR-USE-02 when the app is not running rather than the device being broken it says to run the app`() {
        assertContains(ConnectionProblem.AppNotRunning.toMessage().action, "실행")
    }

    @Test
    fun `FR-CON-03 version mismatch shows both versions and which side to upgrade`() {
        val appNewer = ConnectionProblem.VersionMismatch(hostVersion = 1, appVersion = 2).toMessage()
        assertContains(appNewer.cause, "Host: 1")
        assertContains(appNewer.cause, "앱 SDK: 2")
        assertContains(appNewer.action, "Host를")

        val hostNewer = ConnectionProblem.VersionMismatch(hostVersion = 3, appVersion = 2).toMessage()
        assertContains(hostNewer.action, "SDK")
        assertNotEquals(appNewer.action, hostNewer.action)
    }

    @Test
    fun `FR-CON-04 FR-CON-09 the four states have distinct names and app not running is not shown as connected`() {
        val labels = listOf(
            ConnectionState.Waiting(null),
            ConnectionState.Connected(device, app),
            ConnectionState.Disconnected(device, app, ConnectionProblem.ConnectionClosed),
            ConnectionState.Reconnecting(device, app, ConnectionProblem.AppNotRunning),
        ).map { it.label }
        assertEquals(listOf("연결 대기", "연결됨", "끊김", "재연결 중"), labels)
        assertNotEquals("연결됨", ConnectionState.Waiting(ConnectionProblem.AppNotRunning).label)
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
        assertEquals("2.3.4 (20304)", app.versionText)
        // An app without versionName shows just the code in a recognizable way.
        assertEquals("버전 코드 0", app.copy(versionName = "", versionCode = 0).versionText)
        assertEquals("버전 코드 7", app.copy(versionName = "  ").copy(versionCode = 7).versionText)
        assertEquals("Pixel (emulator-5554)", device.displayName)
        assertEquals("Pixel (emulator-5554) — 오프라인", device.copy(state = DeviceState.Offline).menuLabel)
    }

    @Test
    fun `FR-CON-06 a wirelessly connected device shows its serial and wireless marker instead of the long adb name`() {
        val mdns = Device("adb-R3CX109Q4XK-kzoIWY._adb-tls-connect._tcp", DeviceState.Online, "SM S926N")
        assertEquals("SM S926N (R3CX109Q4XK, 무선)", mdns.displayName)
        assertEquals("SM S926N (192.168.35.92:5555, 무선)", mdns.copy(serial = "192.168.35.92:5555").displayName)
        assertEquals("R3CX109Q4XK, 무선", mdns.copy(model = null).displayName)
        // USB and emulator serials are unchanged.
        assertEquals("SM S926N (R3CX109Q4XK)", mdns.copy(serial = "R3CX109Q4XK").displayName)
        assertEquals("emulator-5554", Device("emulator-5554", DeviceState.Online).displayName)
    }
}
