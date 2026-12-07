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

/** Verifies only the state transition function. No time, no I/O. */
class ConnectionStateTest {
    private val device = Device("emulator-5554", DeviceState.Online, "Pixel")
    private val app = AppInfo("com.example.app", "2.3.4", 20304, "0.1.0")
    private val initial: ConnectionState = ConnectionState.Waiting(null)

    private fun ConnectionState.after(vararg events: ConnectionEvent) = events.fold(this) { state, event -> state.next(event) }

    @Test
    fun `FR-CON-04 a successful handshake moves from waiting to connected`() {
        assertEquals(
            ConnectionState.Connected(device, app),
            initial.after(AttemptStarted, HandshakeSucceeded(device, app)),
        )
    }

    @Test
    fun `FR-CON-09 app not running stays waiting if never connected`() {
        assertEquals(
            ConnectionState.Waiting(ConnectionProblem.AppNotRunning),
            initial.after(AttemptStarted, AttemptFailed(ConnectionProblem.AppNotRunning)),
        )
    }

    @Test
    fun `FR-CON-04 losing a connection goes through disconnected to reconnecting`() {
        val disconnected = initial.after(HandshakeSucceeded(device, app), SessionEnded(ConnectionProblem.ConnectionClosed))
        assertEquals(ConnectionState.Disconnected(device, app, ConnectionProblem.ConnectionClosed), disconnected)
        assertEquals(
            ConnectionState.Reconnecting(device, app, ConnectionProblem.ConnectionClosed),
            disconnected.after(AttemptStarted),
        )
    }

    @Test
    fun `FR-CON-05 failed reconnect attempts stay reconnecting updating only the cause and success becomes connected`() {
        val reconnecting = ConnectionState.Reconnecting(device, app, ConnectionProblem.ConnectionClosed)
        val failed = reconnecting.after(AttemptFailed(ConnectionProblem.AppNotRunning), AttemptStarted)
        assertEquals(ConnectionState.Reconnecting(device, app, ConnectionProblem.AppNotRunning), failed)

        val newApp = app.copy(versionName = "2.3.5")
        assertEquals(ConnectionState.Connected(device, newApp), failed.after(HandshakeSucceeded(device, newApp)))
    }

    @Test
    fun `FR-CON-04 changing the target device discards history and returns to waiting`() {
        val connected = ConnectionState.Connected(device, app)
        assertEquals(ConnectionState.Waiting(null), connected.after(TargetChanged))
    }

    @Test
    fun `FR-CON-03 session end reasons become user-facing causes and version mismatch carries both versions`() {
        assertEquals(ConnectionProblem.VersionMismatch(hostVersion = 1, appVersion = 2), SessionEnd.VersionMismatch(1, 2).toProblem())
        assertEquals(ConnectionProblem.AppNotRunning, SessionEnd.AppNotRunning.toProblem())
        assertEquals(ConnectionProblem.HeartbeatTimeout, SessionEnd.HeartbeatTimeout.toProblem())
        assertEquals(ConnectionProblem.ConnectionClosed, SessionEnd.Closed.toProblem())
        assertEquals(ConnectionProblem.ProtocolError("x"), SessionEnd.ProtocolError("x").toProblem())
    }
}
