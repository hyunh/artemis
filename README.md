<img src="desktopApp/icons/artemis.svg" alt="Artemis icon" width="96">

# Artemis

> **Alpha.** Artemis is in pre-release (`1.0.0-alpha03`). The API and behavior may still change before `1.0.0`; please
> report problems in [Issues](https://github.com/hyunh/artemis/issues).

Artemis lets you look inside the debug build of an Android app from your computer. Add the SDK to your app, and the
Artemis Host app on your computer connects to it over USB (adb) and shows, in real time:

- **Network** — HTTP requests and responses made with OkHttp. A list with filters (URL, method, status), headers and
  bodies, and pretty-printed JSON
- **Layout** — the View hierarchy and Compose tree of the current screen, a screenshot, and node properties.
  Pick a node by clicking the screenshot. Separate windows such as dialogs and bottom sheets are captured too. Turn on
  auto-refresh to follow the screen as it changes
- **Database** — the app's SQLite databases, Room included: tables and views with their row counts, rows page by page,
  and each value as SQLite stored it. Read-only; press Refresh to see changes
- **Preferences** — the app's Preferences DataStore, Proto DataStore and SharedPreferences: keys, types and values.
  Read-only; press Refresh to see changes

![The network view: requests from the sample app, with the selected response on the right](screenshots/network.png)

![The layout view: the View and Compose tree, the screenshot, and the selected node's properties](screenshots/layout.png)

Release builds get a no-op artifact with the same API that does nothing. Captured data never leaves the device and your
computer.

```
Android app (debug)                         Your computer
┌──────────────────────┐   adb forward   ┌───────────────┐
│ App code             │◀───────────────▶│  Artemis Host │
│ + Artemis SDK        │  (USB / Wi-Fi)  │ (desktop app) │
└──────────────────────┘                 └───────────────┘
```

## Requirements

| What | Requirement |
|---|---|
| App | Android 7.0 (API 24) or later, **Kotlin 2.2 or later** |
| Network capture | OkHttp 4.12 or later (the SDK uses the OkHttp your app already has) |
| Compose screens | Compose UI 1.6 or later (the SDK uses the Compose your app already has; apps without Compose still get the View tree) |
| Computer | macOS (tested). Windows and Linux installers are built but not yet tested. Android SDK Platform-Tools (adb) |
| Device | USB debugging or Wireless debugging enabled in Developer options |

## 1. Install the Host

Download the Host for your OS from [GitHub Releases](https://github.com/hyunh/artemis/releases). Pre-releases are
listed there too, marked as such.

Use a Host from the same release as your app's SDK or a newer one: a Host works with SDKs of its own release and older.
A feature added after the app's SDK was released is not available with it; the Host says which SDK version the feature
needs, and the other features keep working.

| OS | Installer | Or run without installing |
|---|---|---|
| macOS (Apple silicon) | `.dmg` | `.zip`: unzip and open `Artemis.app` |
| Windows (x64) | `.msi` | `.zip`: unzip and run `Artemis\Artemis.exe` |
| Linux (x64) | `.deb` | `.tar.gz`: extract and run `Artemis/bin/Artemis` |

Both include their own Java runtime; nothing else needs to be installed.

The Host is not signed. On macOS, the first launch is blocked: open **System Settings > Privacy & Security** and click
**Open Anyway** for Artemis. On Windows, SmartScreen may warn about an unknown publisher.

To run the Host from source instead, clone this repository and run `./gradlew desktopApp:run`. The first run downloads
a JDK.

## 2. Add the SDK to your app

The artifacts are on Maven Central. In your app module's `build.gradle.kts`:

```kotlin
dependencies {
    debugImplementation("io.github.hyunh:artemis-sdk:1.0.0-alpha03")
    releaseImplementation("io.github.hyunh:artemis-sdk-noop:1.0.0-alpha03")
}
```

Debug builds get the working SDK, release builds get the no-op with the same API, so your code stays the same in every
build type. No initialization code is needed: the SDK starts by itself when the app starts and waits for the Host.

The public API is the `hyunh.artemis.sdk` package: `Artemis`, `ArtemisConfig` and `ArtemisInterceptor`. Everything else,
including the classes of `artemis-core` and `artemis-proto`, is internal and may change in any release.

## 3. To see network traffic, add the interceptor to OkHttp

```kotlin
val client = OkHttpClient.Builder()
    // Add it after your other application interceptors (auth headers, etc.) so you see the headers they add.
    .addInterceptor(ArtemisInterceptor())
    .build()
```

Use `addInterceptor`, not `addNetworkInterceptor`. That way you also see requests that fail before connecting (DNS
failures, etc.) and you see decompressed bodies. While no Host is connected, the interceptor records nothing and passes
requests through untouched.

## 4. Run it

1. Run the debug build of your app on the device
2. Open the Artemis Host
3. When the left menu says "Connected", make a request in your app. It shows up in the network view right away

The Host's interface is in English. To switch it to Korean, pick 한국어 under Language at the bottom of the left menu;
the Host remembers it.
Its colors follow the light or dark mode of your OS; pick Light or Dark above the language to keep one.

## Configuration

Only if you need it. Call it at any time; it applies from the next thing captured. It has no effect in release (no-op).

```kotlin
Artemis.configure {
    network = true            // Network capture (on by default)
    layout = true             // Allow layout capture (on by default). When off, the SDK answers the Host's requests that it is off
    storage = true            // Allow reading databases, DataStore and SharedPreferences (on by default)
    maxBodyBytes = 100_000    // Limit on the body size sent to the Host (default 4 MiB). Longer bodies are cut
    maskHeader("X-Api-Key")   // Also hide the value of this header
    unmaskHeader("Cookie")    // Stop hiding a header hidden by default
}
```

- The values of `Authorization`, `Cookie`, `Set-Cookie` and `Proxy-Authorization` are hidden by default. Hiding happens
  on the device, before anything is sent to the Host
- Bodies the Host cannot show (images, video, audio) are sent as their size only
- Stored values (databases, DataStore, SharedPreferences) are shown as they are, without hiding. Turn `storage` off for an
  app whose stored data must not be shown
- `Artemis.isEnabled` is `true` with the SDK and `false` with the no-op

## Using the Host

The window has three panes: a menu on the left, the main view in the middle, and details of what you pick on the right.
Drag the borders between them to resize.

- **Left menu** — connection state (waiting / connected / disconnected / reconnecting), device and app at the top. If
  there are several devices, or several SDK-enabled apps on one device (including the same app in a dual-app or work
  profile), pick one from the menu. The Host reconnects by itself when the connection drops. Below them, pick the
  network or layout view
- **Network** — request list and filters in the middle. Click a row to see the request and response headers and bodies
  on the right
- **Layout** — Capture takes the current screen. Pick a node in the tree or on the screenshot, both in the
  middle, to see its properties on the right. Clicking the same spot again moves to the node underneath. Turn on
  auto-refresh to update the tree and screenshot whenever the screen changes, keeping your selection
- **Database** — the app's databases and their tables on the left (tables kept by Room, SQLite and Android folded
  away), the selected table's rows in the middle, 100 at a time, and every value of the selected row on the right.
  Refresh reads again, keeping the table and page; nothing is read in between. Only databases in the app's `databases`
  folder are shown
- **Preferences** — the app's Preferences DataStore, Proto DataStore and SharedPreferences files on the left. Pick one
  to see its keys, types and values, and a key to see its whole value on the right. Proto DataStore files are shown
  without their schema: field numbers, wire types and raw values, with the other ways a value can be read. Nothing is
  read until you open the view or press Refresh, and values are view-only

The Host looks for adb in `ANDROID_HOME`, `ANDROID_SDK_ROOT`, `PATH`, and then Android Studio's default SDK location.

## Troubleshooting

| Symptom (message in the Host) | What to check |
|---|---|
| "No device is connected." | The USB cable carries data, USB debugging is on, and you accepted the "Allow USB debugging" prompt on the device |
| "No app with the Artemis SDK is running on the device." | You are running the **debug** build. Release builds contain the no-op, which never connects |
| "The app did not respond to the connection request." / stuck reconnecting | The app may be in the background. Android pauses background apps after a few seconds; bring the app to the foreground and it reconnects within a few seconds. A debugger breakpoint has the same effect |
| "Several apps with the Artemis SDK are running on the device." | Pick the app to connect to from the app menu in the left menu |
| Layout capture fails saying capture is turned off | The app turned it off with `Artemis.configure { layout = false }` |
| A second Host does not connect | An app accepts one Host at a time. The one connected first stays |
| A version mismatch message | The SDK and the Host speak different protocol versions. Upgrade the side the message names. Until `1.0.0`, a release may still make such a change |
| "… needs Artemis SDK … or later" | The app's SDK is older than that feature. Upgrade the app's SDK dependency; the other features keep working |

## Dependencies and known conflicts

The SDK brings these libraries into your **debug** build. If your app uses an older version of one of them, Gradle
raises it to this version, in the debug build only.

| Library | Version |
|---|---|
| `com.google.protobuf:protobuf-javalite`, `protobuf-kotlin-lite` | 4.36 |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core` | 1.11 |
| `io.ktor:ktor-io` | 3.6 |
| `org.jetbrains.kotlinx:kotlinx-io-core` | 0.9 |
| `org.jetbrains.kotlin:kotlin-stdlib` | 2.3 |

The release build (no-op) depends only on `kotlin-stdlib` 2.2.0, so it does not change the dependencies of an app on
Kotlin 2.2 or later.

Known conflicts:

- **Apps using Ktor 2.x**: `ktor-io` is raised to 3.x, which Ktor 2.x cannot use, so HTTP calls made with Ktor fail in
  the debug build (`NoSuchMethodError`). Ktor 3.x works. There is no workaround other than moving to Ktor 3
- **Apps using `protobuf-java` (the full runtime)**: the debug build fails with "Duplicate class com.google.protobuf…".
  Remove `protobuf-javalite` from the debug configurations; the SDK works on the full runtime:

  ```kotlin
  configurations.configureEach {
      if (name.startsWith("debug")) exclude(group = "com.google.protobuf", module = "protobuf-javalite")
  }
  ```

## Known limitations

- **Compose shows the semantics tree by default.** Turn on Composition tree in the layout view to see Composable
  function names and where they are called. Screens created before it was turned on have no record; use Restart app
  to recreate them. Recomposition information is not supported yet
- **On API 26–33, screenshots of separate windows such as dialogs are missing** (the tree is there). On API 24–25,
  screenshots are taken at half resolution. These paths have not been tested on real devices
- Screens with hundreds of nodes can take a few hundred ms to capture. The main thread is used in slices of about 8 ms
  at a time so the screen does not stutter
- **Databases of apps with their own SQLite.** Artemis reads a database with the same SQLite the app holds it with,
  because a second SQLite copy in the same process can damage it. Android's SQLite and androidx's bundled SQLite
  (`androidx.sqlite:sqlite-bundled` 2.5 or later, as used by Room's `BundledSQLiteDriver`) are supported; in an app
  that bundles SQLite, a database is read only once the app has opened it. With SQLCipher or another SQLite library in
  the app, databases are listed but not read
- After Artemis reads a database, logcat may show `SQLiteLog` lines such as `(10) POSIX Error : 9 SQLite Error : 3850`.
  They come from Artemis closing its read-only connection and do not affect the data
- **Preferences shows the default locations only**: `files/datastore` and `shared_prefs`. DataStore files created
  elsewhere are not listed. Values longer than 64 KiB show their beginning, and DataStore files over 4 MiB show their
  size only. Reading a SharedPreferences file the app has not opened yet keeps it in the app's memory until the app
  process ends, as if the app had opened it

## Try it with the sample app

This repository contains a sample app with the SDK. Its buttons run network, layout and storage scenarios.

```bash
git clone https://github.com/hyunh/artemis.git && cd artemis
./gradlew androidApp:installDebug   # Install the sample app on the connected device
./gradlew desktopApp:run            # Run the Host
```

Open the sample app on the device and the Host's left menu turns to connected and shows the app info. Tap the buttons in
the sample app's Network section to see requests in the Host's network view, and press Capture in the Host's layout view
to see the current screen. The Database and Preferences views show what the sample app's Storage section wrote.

## Development

| Module | Role |
|---|---|
| `artemis-core` | Framing, messages, sessions (handshake, heartbeat). Kotlin Multiplatform |
| `artemis-proto` | Protobuf schema and codec |
| `artemis-sdk` | The Android library added to apps |
| `artemis-sdk-noop` | Empty implementation for release builds. Same public API as the SDK |
| `desktopApp` | The Host desktop app (Compose Desktop) |
| `androidApp` | Sample app with the SDK |

```bash
./gradlew check     # All tests, lint, requirement-to-test trace, release checks. The single pass/fail command
git config core.hooksPath scripts/git-hooks   # Runs check before each commit (once after cloning)
```

The version of every artifact and the Host is `VERSION_NAME` in `gradle.properties`.

## License

MIT. See [LICENSE](LICENSE).

The Host app contains a Java runtime and third-party libraries under their own licenses. See
[THIRD_PARTY_NOTICES.txt](THIRD_PARTY_NOTICES.txt), also packaged with the app in its `resources/licenses` folder.
