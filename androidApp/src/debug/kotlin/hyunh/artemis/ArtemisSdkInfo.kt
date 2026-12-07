package hyunh.artemis

import hyunh.artemis.sdk.Artemis

/** The debug build contains the SDK, so read the version reported by the SDK actually bundled. */
internal val artemisSdkVersion: String? = Artemis.VERSION
