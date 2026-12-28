# Known limitations

What Artemis does not do yet, or does only under some conditions. See the [README](README.md) for setup and use.

## Layout

- **Compose shows the semantics tree by default.** Turn on Composition tree in the layout view to see Composable
  function names and where they are called. Screens created before it was turned on have no record; use Restart app
  to recreate them. Recomposition information is not supported yet
- **On API 26–33, screenshots of separate windows such as dialogs are missing** (the tree is there). On API 24–25,
  screenshots are taken at half resolution. These paths have not been tested on real devices
- Screens with hundreds of nodes can take a few hundred ms to capture. The main thread is used in slices of about 8 ms
  at a time so the screen does not stutter
- **Capturing while the screen is scrolling or animating can drop about one frame.** Capture takes a full-resolution
  screenshot, which competes with the app's drawing. Capturing a still screen does not drop frames, and neither did
  Auto-refresh, which takes half-resolution screenshots, on the device it was tested on

## Database

- **Databases of apps with their own SQLite.** In most apps (Android's SQLite, including Room's default setup) a
  database is read whether or not the app has it open. Artemis reads a database with the same SQLite the app holds it
  with, because a second SQLite copy in the same process can damage it. Android's SQLite and androidx's bundled SQLite
  (`androidx.sqlite:sqlite-bundled` 2.5 or later, as used by Room's `BundledSQLiteDriver`) are supported; in an app
  that bundles SQLite, a database is read only once the app has opened it. With SQLCipher or another SQLite library in
  the app, databases are listed but not read
- **Encrypted files and files that are not SQLite** are listed with the reason, but not read
- **Long values are cut.** A text value shows its first 4,096 characters, with its full length beside it. A blob shows
  its first 256 bytes, with its full size beside it
- After Artemis reads a database, logcat may show `SQLiteLog` lines such as `(10) POSIX Error : 9 SQLite Error : 3850`.
  They come from Artemis closing its read-only connection and do not affect the data

## Preferences

- **Preferences shows the default locations only**: `files/datastore` and `shared_prefs`. DataStore files created
  elsewhere are not listed. Values longer than 64 KiB show their beginning, and DataStore files over 4 MiB show their
  size only. Reading a SharedPreferences file the app has not opened yet keeps it in the app's memory until the app
  process ends, as if the app had opened it
