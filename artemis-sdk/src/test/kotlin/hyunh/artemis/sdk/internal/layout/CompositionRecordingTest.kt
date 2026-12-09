package hyunh.artemis.sdk.internal.layout

import hyunh.artemis.core.Message
import hyunh.artemis.sdk.internal.RecordingLog
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CompositionRecordingTest {
    private class FakeSwitch(override val available: Boolean = true) : RecordingSwitch {
        var on = false
        val changes = mutableListOf<Boolean>()

        override fun set(on: Boolean) {
            this.on = on
            changes += on
        }
    }

    private class FakeMarker(var present: Boolean = false, var failing: Boolean = false) : RecordingMarker {
        override fun exists() = present

        override fun create() {
            if (failing) throw IOException("disk full")
            present = true
        }

        override fun delete() {
            present = false
        }
    }

    private val switch = FakeSwitch()
    private val marker = FakeMarker()

    /** Tasks scheduled with their delay, run by the test. */
    private val scheduled = mutableListOf<Pair<Long, () -> Unit>>()

    private fun recording(switch: RecordingSwitch = this.switch) =
        CompositionRecording(switch, marker, RecordingLog(), hostWaitMillis = 10_000) { delay, task -> scheduled += delay to task }

    @Test
    fun `FR-LAY-07 NFR-PERF-06 recording is off until the Host turns it on and off again when the session ends`() {
        val recording = recording()
        assertFalse(recording.recording)

        assertEquals(Message.CompositionRecordingState(enabled = true, onRestart = false), recording.request(true, onRestart = false, allowed = true))
        assertTrue(recording.recording)
        assertTrue(switch.on)

        recording.onSessionEnded()
        assertFalse(recording.recording)
        assertFalse(switch.on)
    }

    @Test
    fun `FR-LAY-07 asking for the restart marker writes it, it outlives the session, and turning off removes it`() {
        val recording = recording()

        assertEquals(Message.CompositionRecordingState(true, onRestart = true), recording.request(true, onRestart = true, allowed = true))
        recording.onSessionEnded()
        assertTrue(marker.present, "kept until the Host turns recording off")

        // A later session turns it on without the restart flag: the marker stays.
        assertEquals(Message.CompositionRecordingState(true, onRestart = true), recording.request(true, onRestart = false, allowed = true))
        assertEquals(Message.CompositionRecordingState(false, onRestart = false), recording.request(false, onRestart = false, allowed = true))
        assertFalse(marker.present)
        assertFalse(switch.on)
    }

    @Test
    fun `FR-LAY-07 an app start with the marker records from the first screen and stays on once a Host connects`() {
        marker.present = true
        val recording = recording()

        recording.startFromMarker()
        assertTrue(recording.recording)
        assertTrue(switch.on)
        assertEquals(listOf(10_000L), scheduled.map { it.first })

        recording.onHostConnected()
        scheduled.single().second()
        assertTrue(recording.recording)
        assertTrue(marker.present)
    }

    @Test
    fun `NFR-PERF-06 an app start with the marker stops recording and removes the marker if no Host connects in time`() {
        marker.present = true
        val recording = recording()
        recording.startFromMarker()

        scheduled.single().second()

        assertFalse(recording.recording)
        assertFalse(switch.on)
        assertFalse(marker.present)
    }

    @Test
    fun `NFR-PERF-06 an app start without the marker records nothing and schedules nothing`() {
        val recording = recording()

        recording.startFromMarker()

        assertFalse(recording.recording)
        assertEquals(emptyList(), switch.changes)
        assertEquals(emptyList(), scheduled)
    }

    @Test
    fun `FR-SDK-03 recording is not turned on while the app's settings turn layout capture off`() {
        val recording = recording()

        val state = recording.request(true, onRestart = true, allowed = false)

        assertEquals(Message.CompositionRecordingState(false, onRestart = false, reason = LayoutRequests.DISABLED), state)
        assertFalse(switch.on)
        assertFalse(marker.present)
    }

    @Test
    fun `NFR-COMPAT-05 an app without Compose answers with the reason and never records`() {
        val recording = recording(FakeSwitch(available = false))
        marker.present = true

        recording.startFromMarker()
        assertFalse(recording.recording)
        assertEquals(CompositionRecorder.NO_COMPOSE, recording.request(true, onRestart = false, allowed = true).reason)
        assertFalse(recording.recording)
    }

    @Test
    fun `NFR-REL-01 a marker that cannot be written still turns recording on and reports why`() {
        marker.failing = true
        val recording = recording()

        val state = recording.request(true, onRestart = true, allowed = true)

        assertTrue(state.enabled)
        assertFalse(state.onRestart)
        assertTrue(state.reason!!.contains("disk full"), state.reason)
    }

    @Test
    fun `NFR-REL-01 a failing switch is reported instead of thrown`() {
        val throwing = object : RecordingSwitch {
            override val available = true

            override fun set(on: Boolean) = throw IllegalStateException("broken")
        }
        val recording = recording(throwing)

        val state = recording.request(true, onRestart = false, allowed = true)
        recording.onSessionEnded()
        marker.present = true
        recording.startFromMarker()

        assertFalse(state.enabled)
        assertTrue(state.reason != null)
    }

    @Test
    fun `FR-LAY-07 the stand-in for environments without Compose never records`() {
        val state = CompositionRecorder.Unsupported.request(true, onRestart = true, allowed = true)

        assertFalse(state.enabled)
        assertEquals(CompositionRecorder.NO_COMPOSE, state.reason)
        assertNull(CompositionRecorder.Unsupported.request(false, onRestart = false, allowed = true).reason)
    }
}
