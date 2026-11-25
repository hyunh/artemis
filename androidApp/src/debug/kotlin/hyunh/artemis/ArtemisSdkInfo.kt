package hyunh.artemis

import hyunh.artemis.sdk.Artemis

/** debug 빌드에는 SDK가 들어 있으므로, 실제로 탑재된 SDK가 보고하는 버전을 읽는다. */
internal val artemisSdkVersion: String? = Artemis.VERSION
