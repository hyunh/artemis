package hyunh.artemis.proto

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.ArtemisProtocol
import hyunh.artemis.core.DeviceSettings
import hyunh.artemis.core.Insets
import hyunh.artemis.core.Message

/**
 * One of each message the 1.0.0-alpha04 SDK sends to the Host, by name. `compat/1.0.0-alpha04.txt` holds the bytes
 * that SDK encodes them to. Never change these values or that file: they stand for an SDK that is already published.
 *
 * The same messages as 1.0.0-alpha02, except that AppHello lists the device settings feature and a layout capture
 * carries the device settings.
 */
internal object Alpha04Messages {
    val sdkToHost: Map<String, Message> = Alpha02Messages.sdkToHost + mapOf(
        "AppHello" to Message.AppHello(
            ArtemisProtocol.VERSION,
            AppInfo(
                "com.example.app",
                "2.3.4",
                20304,
                "1.0.0-alpha04",
                linkedSetOf(
                    "layout.capture", "layout.auto_refresh", "layout.composition_tree", "storage.database", "storage.preferences",
                    "layout.device_settings",
                ),
            ),
        ),
        "LayoutCapture" to (Alpha02Messages.sdkToHost.getValue("LayoutCapture") as Message.LayoutCapture).copy(
            settings = DeviceSettings(
                fontScale = 0.8f,
                boldText = false,
                widthPx = 1440,
                heightPx = 3120,
                widthDp = 411,
                heightDp = 891,
                smallestWidthDp = 411,
                densityDpi = 560,
                defaultDensityDpi = 600,
                darkMode = false,
                locale = "ko-KR",
                rtl = false,
                statusBar = Insets(0, 145, 0, 0),
                navigationBar = Insets(0, 0, 0, 84),
                cutout = Insets(0, 145, 0, 0),
            ),
        ),
    )
}
