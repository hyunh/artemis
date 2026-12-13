package hyunh.artemis.host.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.use
import hyunh.artemis.core.AppInfo
import hyunh.artemis.host.adb.Device
import hyunh.artemis.host.adb.DeviceState
import hyunh.artemis.host.connection.ConnectionState
import hyunh.artemis.host.layout.LayoutState
import hyunh.artemis.host.storage.StorageFailure
import hyunh.artemis.host.storage.StorageHeader
import hyunh.artemis.host.storage.StorageStatus
import hyunh.artemis.host.storage.database.DatabaseState
import hyunh.artemis.host.storage.preferences.PreferencesState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/** Draws the storage screens and the shared table into an offscreen scene to catch errors that only show when drawing. */
class StorageRenderTest {
    private val phone = Device("emulator-5554", DeviceState.Online, "Pixel")
    private val app = AppInfo("com.example.app", "1.0", 1, "1.0.0")

    @OptIn(ExperimentalComposeUiApi::class)
    private fun ImageComposeScene.drag(fromX: Float, toX: Float, y: Float) {
        sendPointerEvent(PointerEventType.Press, Offset(fromX, y))
        for (step in 1..5) sendPointerEvent(PointerEventType.Move, Offset(fromX + (toX - fromX) * step / 5, y))
        sendPointerEvent(PointerEventType.Release, Offset(toX, y))
        render()
    }

    @Test
    fun `FR-GUI-01 FR-GUI-03 the database and preferences screens draw in both languages, with a failure and while reading`() {
        val headers = listOf(
            StorageHeader(),
            StorageHeader(StorageStatus.Reading(1)),
            StorageHeader(StorageStatus.Failed(StorageFailure.Rejected("not supported")), readAtMs = 1_000),
            StorageHeader(StorageStatus.Failed(StorageFailure.TimedOut)),
        )
        for (language in Language.entries) for (feature in listOf(Feature.Database, Feature.Preferences)) for (header in headers) {
            ImageComposeScene(1440, 860).use { scene ->
                scene.setContent {
                    MaterialTheme {
                        HostScreen(
                            state = ConnectionState.Connected(phone, app),
                            devices = listOf(phone),
                            target = phone,
                            entries = emptyList(),
                            layout = LayoutState(),
                            captureTimeout = 5.seconds,
                            onSelectDevice = {},
                            onClear = {},
                            onCapture = {},
                            initialFeature = feature,
                            language = language,
                            database = DatabaseState(header),
                            preferences = PreferencesState(header),
                        )
                    }
                }
                scene.render()
                // Drag the border between the list of stores and the content both ways, past its limits too.
                scene.drag(232f + 280f, 1200f, 500f)
                scene.drag(700f, 0f, 500f)
            }
        }
    }

    @Test
    fun `the shared table draws many rows and columns, muted cells and a selected row, and its columns resize`() {
        val columns = List(12) { TableColumn("column $it", subtitle = if (it % 2 == 0) "INTEGER" else null) }
        ImageComposeScene(900, 600).use { scene ->
            scene.setContent {
                MaterialTheme {
                    DataTable(
                        columns = columns,
                        rowCount = 10_000,
                        cell = { row, column -> if (column == 1) TableCell("NULL", muted = true) else TableCell("r$row c$column " + "x".repeat(column * 10)) },
                        selectedRow = 3,
                    )
                }
            }
            scene.render()
            // The border on the right of the first column's header.
            scene.drag(165f, 400f, 15f)
            scene.drag(400f, 0f, 15f)
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `the shared table's header keeps its own height, so every row shows below it and clicking it selects it`() {
        val clicked = mutableListOf<Int>()
        ImageComposeScene(900, 600).use { scene ->
            scene.setContent {
                MaterialTheme {
                    DataTable(
                        columns = listOf(TableColumn("key"), TableColumn("type"), TableColumn("value")),
                        rowCount = 10,
                        cell = { row, column -> TableCell("r$row c$column") },
                        onSelectRow = { clicked += it },
                    )
                }
            }
            scene.render()
            // Click down the table below the header; every row must be hit at least once.
            for (y in 40..580 step 6) {
                scene.sendPointerEvent(PointerEventType.Press, Offset(100f, y.toFloat()))
                scene.sendPointerEvent(PointerEventType.Release, Offset(100f, y.toFloat()))
                scene.render()
            }
        }
        assertEquals((0..9).toList(), clicked.distinct().sorted(), "every row shows and takes clicks")
    }
}
