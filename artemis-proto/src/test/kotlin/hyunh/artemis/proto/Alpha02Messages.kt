package hyunh.artemis.proto

import hyunh.artemis.core.AppInfo
import hyunh.artemis.core.ArtemisProtocol
import hyunh.artemis.core.Message

/**
 * One of each message the 1.0.0-alpha02 SDK sends to the Host, by name. `compat/1.0.0-alpha02.txt` holds the bytes
 * that SDK encodes them to. Never change these values or that file: they stand for an SDK that is already published.
 *
 * The same messages as 1.0.0-alpha01, except that this SDK's AppHello lists its features.
 */
internal object Alpha02Messages {
    val sdkToHost: Map<String, Message> = Alpha01Messages.sdkToHost + (
        "AppHello" to Message.AppHello(
            ArtemisProtocol.VERSION,
            AppInfo(
                "com.example.app",
                "2.3.4",
                20304,
                "1.0.0-alpha02",
                linkedSetOf("layout.capture", "layout.auto_refresh", "layout.composition_tree", "storage.database", "storage.preferences"),
            ),
        )
    )
}
