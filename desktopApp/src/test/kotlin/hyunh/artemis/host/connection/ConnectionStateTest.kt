package hyunh.artemis.host.connection

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.SessionEnd
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.connection.ConnectionEvent.AttemptFailed
import hyunh.artemis.host.connection.ConnectionEvent.AttemptStarted
import hyunh.artemis.host.connection.ConnectionEvent.HandshakeSucceeded
import hyunh.artemis.host.connection.ConnectionEvent.SessionEnded
import hyunh.artemis.host.connection.ConnectionEvent.TargetChanged
import kotlin.test.Test
import kotlin.test.assertEquals

/** 상태 전이 함수만 검증한다. 시간도 입출력도 없다. */
class ConnectionStateTest {
    private val device = Device("emulator-5554", DeviceState.Online, "Pixel")
    private val app = AppInfo("com.example.app", "2.3.4", 20304, "0.1.0")
    private val initial: ConnectionState = ConnectionState.Waiting(null)

    private fun ConnectionState.after(vararg events: ConnectionEvent) = events.fold(this) { state, event -> state.next(event) }

    @Test
    fun `FR-CON-04 핸드셰이크에 성공하면 연결 대기에서 연결됨이 된다`() {
        assertEquals(
            ConnectionState.Connected(device, app),
            initial.after(AttemptStarted, HandshakeSucceeded(device, app)),
        )
    }

    @Test
    fun `FR-CON-09 한 번도 연결되지 않았다면 앱 미실행은 연결 대기로 남는다`() {
        assertEquals(
            ConnectionState.Waiting(ConnectionProblem.AppNotRunning),
            initial.after(AttemptStarted, AttemptFailed(ConnectionProblem.AppNotRunning)),
        )
    }

    @Test
    fun `FR-CON-04 연결됐다가 끊기면 끊김을 거쳐 재연결 중이 된다`() {
        val disconnected = initial.after(HandshakeSucceeded(device, app), SessionEnded(ConnectionProblem.ConnectionClosed))
        assertEquals(ConnectionState.Disconnected(device, app, ConnectionProblem.ConnectionClosed), disconnected)
        assertEquals(
            ConnectionState.Reconnecting(device, app, ConnectionProblem.ConnectionClosed),
            disconnected.after(AttemptStarted),
        )
    }

    @Test
    fun `FR-CON-05 재연결 시도가 실패해도 재연결 중에 머물며 원인만 갱신하고 성공하면 연결됨이 된다`() {
        val reconnecting = ConnectionState.Reconnecting(device, app, ConnectionProblem.ConnectionClosed)
        val failed = reconnecting.after(AttemptFailed(ConnectionProblem.AppNotRunning), AttemptStarted)
        assertEquals(ConnectionState.Reconnecting(device, app, ConnectionProblem.AppNotRunning), failed)

        val newApp = app.copy(versionName = "2.3.5")
        assertEquals(ConnectionState.Connected(device, newApp), failed.after(HandshakeSucceeded(device, newApp)))
    }

    @Test
    fun `FR-CON-04 대상 기기를 바꾸면 이전 이력을 버리고 연결 대기로 돌아간다`() {
        val connected = ConnectionState.Connected(device, app)
        assertEquals(ConnectionState.Waiting(null), connected.after(TargetChanged))
    }

    @Test
    fun `FR-CON-03 세션 종료 이유를 사용자에게 보일 원인으로 바꾸며 버전 불일치는 양쪽 버전을 담는다`() {
        assertEquals(ConnectionProblem.VersionMismatch(hostVersion = 1, appVersion = 2), SessionEnd.VersionMismatch(1, 2).toProblem())
        assertEquals(ConnectionProblem.AppNotRunning, SessionEnd.AppNotRunning.toProblem())
        assertEquals(ConnectionProblem.HeartbeatTimeout, SessionEnd.HeartbeatTimeout.toProblem())
        assertEquals(ConnectionProblem.ConnectionClosed, SessionEnd.Closed.toProblem())
        assertEquals(ConnectionProblem.ProtocolError("x"), SessionEnd.ProtocolError("x").toProblem())
    }
}
