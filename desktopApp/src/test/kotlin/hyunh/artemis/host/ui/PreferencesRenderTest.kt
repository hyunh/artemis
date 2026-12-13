package hyunh.artemis.host.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.use
import hyunh.artemis.core.PreferencesFileInfo
import hyunh.artemis.core.PreferencesKind
import hyunh.artemis.host.storage.StorageHeader
import hyunh.artemis.host.storage.StorageStatus
import hyunh.artemis.host.storage.preferences.KeyValueEntry
import hyunh.artemis.host.storage.preferences.PreferencesActions
import hyunh.artemis.host.storage.preferences.PreferencesContent
import hyunh.artemis.host.storage.preferences.PreferencesState
import hyunh.artemis.host.storage.preferences.ProtoReading
import hyunh.artemis.host.storage.preferences.ProtoRow
import hyunh.artemis.host.storage.preferences.StoreRef
import hyunh.artemis.host.storage.preferences.StoredValue
import hyunh.artemis.host.storage.preferences.WireType
import kotlin.test.Test
import kotlin.test.assertEquals

/** Draws the preferences screen into an offscreen scene to catch errors that only show when drawing. */
class PreferencesRenderTest {
    private val settings = StoreRef(PreferencesKind.PreferencesDataStore, "settings.preferences_pb")
    private val profile = StoreRef(PreferencesKind.ProtoDataStore, "profile.pb")
    private val prefs = StoreRef(PreferencesKind.SharedPreferences, "prefs")
    private val files = listOf(
        PreferencesFileInfo(settings.kind, settings.name, 230),
        PreferencesFileInfo(profile.kind, profile.name, 87),
        PreferencesFileInfo(prefs.kind, prefs.name, 2_000_000),
    )

    private val entries = listOf(
        KeyValueEntry("boolean", StoredValue.BooleanValue(true)),
        KeyValueEntry("bytes", StoredValue.Bytes(ByteArray(100) { it.toByte() }, originalSize = 70_000)),
        KeyValueEntry("double", StoredValue.DoubleValue(0.1)),
        KeyValueEntry("empty", StoredValue.Text("")),
        KeyValueEntry("float", StoredValue.FloatValue(1.5f)),
        KeyValueEntry("int", StoredValue.IntValue(-1)),
        KeyValueEntry("long", StoredValue.LongValue(Long.MAX_VALUE)),
        KeyValueEntry("set", StoredValue.TextSet(listOf("a", "b"), originalBytes = 70_000, originalItems = 9)),
        KeyValueEntry("text", StoredValue.Text("line 1\nline 2 " + "x".repeat(5_000), originalBytes = 100_000)),
        KeyValueEntry("new", StoredValue.Unknown(9)),
    )

    private val rows = listOf(
        ProtoRow("1", "1", 0, WireType.LengthDelimited, listOf(ProtoReading.Text("Hyun"), ProtoReading.Bytes(4)), StoredValue.Bytes("Hyun".toByteArray())),
        ProtoRow("2", "2", 0, WireType.Varint, listOf(ProtoReading.Scalar("int", "37"), ProtoReading.Scalar("sint", "-19"))),
        ProtoRow("4", "4", 0, WireType.LengthDelimited, listOf(ProtoReading.Message(1), ProtoReading.Bytes(7)), StoredValue.Bytes(ByteArray(7))),
        ProtoRow("4.1", "4.1", 1, WireType.Fixed64, listOf(ProtoReading.Scalar("int64", "1"), ProtoReading.Scalar("double", "4.9E-324"))),
        ProtoRow("11", "11", 0, WireType.LengthDelimited, listOf(ProtoReading.Bytes(4), ProtoReading.PackedVarints(List(20) { it.toLong() }, 300))),
    )

    private val states = listOf(
        PreferencesState(StorageHeader(StorageStatus.Reading(1))),
        PreferencesState(files = emptyList()),
        PreferencesState(files = files),
        PreferencesState(StorageHeader(StorageStatus.Reading(2)), files, selected = prefs),
        PreferencesState(files = files, selected = prefs),
        PreferencesState(files = files, selected = settings, content = PreferencesContent.Entries(settings, entries)),
        PreferencesState(files = files, selected = prefs, content = PreferencesContent.Entries(prefs, entries.take(2), totalEntries = 5_000)),
        PreferencesState(files = files, selected = prefs, content = PreferencesContent.Entries(prefs, emptyList())),
        PreferencesState(files = files, selected = profile, content = PreferencesContent.ProtoFields(profile, rows, truncated = true)),
        PreferencesState(files = files, selected = profile, content = PreferencesContent.ProtoFields(profile, emptyList())),
        PreferencesState(files = files, selected = profile, content = PreferencesContent.TooLarge(profile, 9_000_000)),
        PreferencesState(files = files, selected = settings, content = PreferencesContent.Unreadable(settings, 3)),
    ) + entries.map {
        PreferencesState(files = files, selected = settings, content = PreferencesContent.Entries(settings, entries), selectedItem = it.key)
    } + rows.map {
        PreferencesState(files = files, selected = profile, content = PreferencesContent.ProtoFields(profile, rows), selectedItem = it.id)
    }

    @Test
    fun `FR-STO-20 FR-STO-21 FR-STO-22 FR-STO-23 FR-GUI-03 the preferences screen draws every kind of content and detail in both languages`() {
        for (language in Language.entries) for (state in states) {
            ImageComposeScene(1440, 860).use { scene ->
                scene.setContent {
                    CompositionLocalProvider(LocalStrings provides language.strings) {
                        MaterialTheme { PreferencesScreen(state, PreferencesActions.None, PaneWidths()) }
                    }
                }
                scene.render()
            }
        }
    }

    @OptIn(ExperimentalComposeUiApi::class)
    private fun ImageComposeScene.click(x: Float, y: Float) {
        sendPointerEvent(PointerEventType.Press, Offset(x, y))
        sendPointerEvent(PointerEventType.Release, Offset(x, y))
        render()
    }

    @Test
    fun `FR-STO-23 clicking a store in the list reads it`() {
        val selectedStores = mutableListOf<StoreRef>()
        val actions = object : PreferencesActions {
            override fun select(store: StoreRef) {
                selectedStores += store
            }
        }
        val state = PreferencesState(files = files, selected = settings, content = PreferencesContent.Entries(settings, entries))
        ImageComposeScene(1440, 860).use { scene ->
            scene.setContent {
                CompositionLocalProvider(LocalStrings provides EnglishStrings) {
                    MaterialTheme { PreferencesScreen(state, actions, PaneWidths()) }
                }
            }
            scene.render()
            // Click down the list of stores, without depending on exact row heights.
            for (y in 60..840 step 6) scene.click(100f, y.toFloat())
        }
        assertEquals(listOf(settings, profile, prefs), selectedStores.distinct())
    }

    @Test
    fun `FR-STO-23 clicking a key in the table selects it, and a Proto DataStore field likewise`() {
        val selected = mutableListOf<String?>()
        val actions = object : PreferencesActions {
            override fun selectItem(id: String?) {
                selected += id
            }
        }
        for (state in listOf(
            PreferencesState(files = files, selected = settings, content = PreferencesContent.Entries(settings, entries)),
            PreferencesState(files = files, selected = profile, content = PreferencesContent.ProtoFields(profile, rows)),
        )) {
            ImageComposeScene(1440, 860).use { scene ->
                scene.setContent {
                    CompositionLocalProvider(LocalStrings provides EnglishStrings) {
                        MaterialTheme { PreferencesScreen(state, actions, PaneWidths()) }
                    }
                }
                scene.render()
                // Click down the table, without depending on exact row heights.
                for (y in 60..840 step 6) scene.click(600f, y.toFloat())
            }
        }
        assertEquals(entries.map { it.key } + rows.map { it.id }, selected.distinct())
    }
}
