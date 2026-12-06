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
    fun `FR-CON-06 앱 목록은 같은 앱의 사용자 공간을 구분해 보이고 앱이 하나라도 있으면 고를 수 있다`() {
        assertEquals("com.example.app · 사용자 95", SocketName("com.example.app", 95).label)
        assertFalse(showsAppPicker(emptyList()))
        assertTrue(showsAppPicker(listOf(SocketName("com.example.app", 0))))
        val missing = ConnectionProblem.SelectedAppMissing(SocketName("com.example.app", 95)).toMessage()
        assertTrue("사용자 95" in missing.cause, missing.cause)
    }

    @Test
    fun `NFR-USE-02 앱이 응답하지 않으면 백그라운드에서 정지되었을 가능성과 조치를 먼저 알려준다`() {
        for (problem in listOf(ConnectionProblem.HandshakeTimeout, ConnectionProblem.HeartbeatTimeout)) {
            val action = problem.toMessage().action
            assertTrue(action.startsWith("앱이 백그라운드에 있으면") && "화면에 띄우세요" in action, "$problem: $action")
        }
    }

    @Test
    fun `NFR-USE-02 연결 실패 원인마다 원인과 다음 조치를 알려준다`() {
        allProblems.forEach { problem ->
            val message = problem.toMessage()
            assertTrue(message.cause.isNotBlank() && message.action.isNotBlank(), "$problem 의 안내가 비어 있다")
        }
    }

    @Test
    fun `NFR-USE-02 adb 미설치는 찾아본 곳과 설치 방법을 알려준다`() {
        val message = ConnectionProblem.AdbNotFound.toMessage()
        assertContains(message.cause, "ANDROID_HOME")
        assertContains(message.cause, "PATH")
        assertContains(message.cause, "기본 SDK 위치")
        assertContains(message.action, "Platform-Tools")
    }

    @Test
    fun `NFR-USE-02 기기 없음은 USB 디버깅을 켜라고 안내하고 권한 대기는 기기에서 허용하라고 안내한다`() {
        assertContains(ConnectionProblem.NoDevice.toMessage().action, "USB 디버깅")
        val unauthorized = ConnectionProblem.DeviceUnauthorized(device.copy(state = DeviceState.Unauthorized)).toMessage()
        assertContains(unauthorized.cause, device.serial)
        assertContains(unauthorized.action, "허용")
    }

    @Test
    fun `NFR-USE-02 기기가 고장난 것이 아니라 앱이 실행 중이 아니면 앱을 실행하라고 안내한다`() {
        assertContains(ConnectionProblem.AppNotRunning.toMessage().action, "실행")
    }

    @Test
    fun `FR-CON-03 버전 불일치 안내는 양쪽 버전과 어느 쪽을 올릴지 보여준다`() {
        val appNewer = ConnectionProblem.VersionMismatch(hostVersion = 1, appVersion = 2).toMessage()
        assertContains(appNewer.cause, "Host: 1")
        assertContains(appNewer.cause, "앱 SDK: 2")
        assertContains(appNewer.action, "Host를")

        val hostNewer = ConnectionProblem.VersionMismatch(hostVersion = 3, appVersion = 2).toMessage()
        assertContains(hostNewer.action, "SDK")
        assertNotEquals(appNewer.action, hostNewer.action)
    }

    @Test
    fun `FR-CON-04 FR-CON-09 네 가지 상태를 서로 다른 이름으로 표시하며 앱 미실행은 연결됨으로 보이지 않는다`() {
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
    fun `FR-CON-06 고른 기기가 빠져 한 대만 남아도 다른 기기를 고를 수 있게 선택 메뉴를 보여준다`() {
        assertTrue(showsDevicePicker(listOf(device)), "한 대만 남았을 때 메뉴가 없으면 고른 기기를 기다리는 상태에서 벗어날 수 없다")
        assertTrue(showsDevicePicker(listOf(device, device.copy(serial = "R58M123"))))
        assertEquals(false, showsDevicePicker(emptyList()))
    }

    @Test
    fun `FR-GUI-02 앱 정보는 패키지명과 앱 버전과 SDK 버전을 담는다`() {
        val connected = ConnectionState.Connected(device, app)
        assertEquals(app, connected.app)
        assertEquals("2.3.4 (20304)", app.versionText)
        // versionName이 없는 앱은 코드만 알아볼 수 있게 보인다.
        assertEquals("버전 코드 0", app.copy(versionName = "", versionCode = 0).versionText)
        assertEquals("버전 코드 7", app.copy(versionName = "  ").copy(versionCode = 7).versionText)
        assertEquals("Pixel (emulator-5554)", device.displayName)
        assertEquals("Pixel (emulator-5554) — 오프라인", device.copy(state = DeviceState.Offline).menuLabel)
    }

    @Test
    fun `FR-CON-06 무선 연결 기기는 긴 adb 이름 대신 기기 serial과 무선임을 보인다`() {
        val mdns = Device("adb-R3CX109Q4XK-kzoIWY._adb-tls-connect._tcp", DeviceState.Online, "SM S926N")
        assertEquals("SM S926N (R3CX109Q4XK, 무선)", mdns.displayName)
        assertEquals("SM S926N (192.168.35.92:5555, 무선)", mdns.copy(serial = "192.168.35.92:5555").displayName)
        assertEquals("R3CX109Q4XK, 무선", mdns.copy(model = null).displayName)
        // USB와 에뮬레이터는 그대로다.
        assertEquals("SM S926N (R3CX109Q4XK)", mdns.copy(serial = "R3CX109Q4XK").displayName)
        assertEquals("emulator-5554", Device("emulator-5554", DeviceState.Online).displayName)
    }
}
