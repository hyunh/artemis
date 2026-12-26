package hyunh.artemis.proto

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.ArtemisProtocol
import hyunh.artemis.core.ComposableAttributes
import hyunh.artemis.core.CompositionStatus
import hyunh.artemis.core.DatabaseFile
import hyunh.artemis.core.DatabaseMessage
import hyunh.artemis.core.DatabaseProblem
import hyunh.artemis.core.DatabaseTable
import hyunh.artemis.core.HttpBody
import hyunh.artemis.core.HttpHeader
import hyunh.artemis.core.Insets
import hyunh.artemis.core.LayoutNode
import hyunh.artemis.core.Message
import hyunh.artemis.core.NodeKind
import hyunh.artemis.core.PreferencesFileInfo
import hyunh.artemis.core.PreferencesKind
import hyunh.artemis.core.PreferencesMessage
import hyunh.artemis.core.Rect
import hyunh.artemis.core.Screenshot
import hyunh.artemis.core.SemanticsAttributes
import hyunh.artemis.core.SharedPreferenceEntry
import hyunh.artemis.core.SharedPreferenceValue
import hyunh.artemis.core.SqlValue
import hyunh.artemis.core.SqliteEngine
import hyunh.artemis.core.TableColumn
import hyunh.artemis.core.TableKind
import hyunh.artemis.core.ViewAttributes
import hyunh.artemis.core.Visibility
import hyunh.artemis.core.WindowCapture

/**
 * One of each message the 1.0.0-alpha01 SDK sends to the Host, by name. `compat/1.0.0-alpha01.txt` holds the bytes
 * that SDK encodes them to. Never change these values or that file: they stand for an SDK that is already published.
 */
internal object Alpha01Messages {
    private val columns = listOf(
        TableColumn("id", "INTEGER", notNull = true, primaryKey = 1),
        TableColumn("name", "TEXT", notNull = false, primaryKey = 0),
    )

    val sdkToHost: Map<String, Message> = linkedMapOf(
        "AppHello" to Message.AppHello(ArtemisProtocol.VERSION, AppInfo("com.example.app", "2.3.4", 20304, "1.0.0-alpha01")),
        "Pong" to Message.Pong(7),
        "NetworkRequest" to Message.NetworkRequest(
            id = 1,
            startTimeMs = 1_795_000_000_000,
            method = "POST",
            url = "https://api.example.com/v1/items?q=1",
            headers = listOf(HttpHeader("Content-Type", "application/json"), HttpHeader("Authorization", "<masked>", masked = true)),
            body = HttpBody("{\"a\":1}".encodeToByteArray(), totalSize = 7, truncated = false),
        ),
        "NetworkResponse" to Message.NetworkResponse(
            id = 1,
            statusCode = 201,
            headers = listOf(HttpHeader("Set-Cookie", "<masked>", masked = true)),
            body = HttpBody(ByteArray(10) { it.toByte() }, totalSize = HttpBody.UNKNOWN_SIZE, truncated = true),
            durationMs = 42,
        ),
        "NetworkFailure" to Message.NetworkFailure(id = 2, reason = "SocketTimeoutException: timeout", durationMs = 10_000),
        "LayoutCapture" to Message.LayoutCapture(
            requestId = 3,
            capturedAtMs = 1_795_000_000_000,
            density = 3.5f,
            windows = listOf(
                WindowCapture(
                    title = "MainActivity",
                    bounds = Rect(0, 0, 1440, 3120),
                    screenshot = Screenshot(byteArrayOf(-1, -40, -1, -32), width = 720, height = 1560, scale = 0.5f),
                    nodes = listOf(
                        LayoutNode(
                            id = 1, parentId = LayoutNode.NO_PARENT, kind = NodeKind.View, name = "AndroidComposeView",
                            bounds = Rect(0, 0, 1440, 3120), key = 7L shl 33,
                            view = ViewAttributes("androidx.compose.ui.platform.AndroidComposeView", "content", Insets(1, 2, 3, 4), Insets(5, 6, 7, 8), Visibility.Visible, 0.5f, "#FFFAFAFA"),
                        ),
                        LayoutNode(
                            id = 2, parentId = 1, kind = NodeKind.Compose, name = "Button", bounds = Rect(56, 183, 659, 273),
                            semantics = SemanticsAttributes(listOf("OK"), "Confirm", "ok-button", "Button", listOf("Disabled" to "false")),
                            key = (7L shl 33) or (1L shl 32) or 42,
                        ),
                    ),
                    composables = listOf(
                        LayoutNode(
                            id = 3, parentId = 1, kind = NodeKind.Composable, name = "Greeting", bounds = Rect(56, 183, 659, 273),
                            key = Long.MIN_VALUE or 99, composable = ComposableAttributes("MainActivity.kt", 42, library = false, semanticsNodeId = 2),
                        ),
                    ),
                ),
                WindowCapture(title = "Dialog", bounds = Rect(100, 1000, 1340, 1600), screenshot = null, nodes = emptyList()),
            ),
            notes = listOf("dialogs are missing from the screenshot"),
            frame = 12,
            composition = CompositionStatus.Partial,
        ),
        "LayoutCaptureFailed" to Message.LayoutCaptureFailed(requestId = 3, reason = "no activity"),
        "LayoutUnchanged" to Message.LayoutUnchanged(requestId = 4),
        "CompositionRecordingState" to Message.CompositionRecordingState(enabled = true, onRestart = false, reason = "cannot write the marker"),
        "DatabaseFailed" to DatabaseMessage.Failed(9, "Reading is turned off"),
        "Databases" to DatabaseMessage.Databases(
            10,
            listOf(
                DatabaseFile(
                    name = "app.db",
                    sizeBytes = 98_304,
                    engine = SqliteEngine.Framework,
                    tables = listOf(
                        DatabaseTable("User", TableKind.Table, internal = false, rowCount = 1_000_000, columns = columns),
                        DatabaseTable("room_master_table", TableKind.Table, internal = true, rowCount = 1, columns = emptyList()),
                    ),
                ),
                DatabaseFile("cipher.db", 512, SqliteEngine.None, DatabaseProblem.OtherSqliteLibrary, "libsqlcipher.so"),
            ),
        ),
        "DatabasePage" to DatabaseMessage.Page(
            requestId = 12,
            database = "app.db",
            table = "User",
            engine = SqliteEngine.Bundled,
            columns = columns,
            offset = 500,
            totalRows = 1_000_000,
            rows = listOf(
                listOf(SqlValue.Integer(-1), SqlValue.Text("Hyun \"한\" 😀")),
                listOf(SqlValue.Real(0.5), SqlValue.Null),
                listOf(SqlValue.Text("abc", length = 5000), SqlValue.Blob(byteArrayOf(0, -1, 2), length = 204_800)),
            ),
            shortened = true,
        ),
        "PreferencesFailed" to PreferencesMessage.Failed(8, "Reading is turned off"),
        "PreferencesFiles" to PreferencesMessage.Files(
            9,
            listOf(
                PreferencesFileInfo(PreferencesKind.PreferencesDataStore, "settings.preferences_pb", 230),
                PreferencesFileInfo(PreferencesKind.ProtoDataStore, "profile.pb", 87),
                PreferencesFileInfo(PreferencesKind.SharedPreferences, "sample_prefs", 456),
            ),
        ),
        "DataStoreFile" to PreferencesMessage.DataStoreFile(11, PreferencesKind.ProtoDataStore, "profile.pb", 3, byteArrayOf(8, 1, 0), tooLarge = false),
        "SharedPreferencesFile" to PreferencesMessage.SharedPreferencesFile(
            13,
            "sample_prefs",
            listOf(
                SharedPreferenceEntry("cut", SharedPreferenceValue.Text("abc", originalBytes = 100_000)),
                SharedPreferenceEntry("int", SharedPreferenceValue.IntValue(-1)),
                SharedPreferenceEntry("long", SharedPreferenceValue.LongValue(Long.MIN_VALUE)),
                SharedPreferenceEntry("float", SharedPreferenceValue.FloatValue(1.25f)),
                SharedPreferenceEntry("bool", SharedPreferenceValue.BooleanValue(false)),
                SharedPreferenceEntry("set", SharedPreferenceValue.StringSet(listOf("a"), originalBytes = 70_000, originalItems = 3)),
            ),
            totalEntries = 20,
        ),
    )
}
