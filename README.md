# LibreFiles

A free, offline, open-source file manager for Android (ARM64), written as a
**Rust engine + native Java 11 UI**. An original alternative in spirit to MT
Manager: dual-pane browsing, archives, developer tools — with zero ads, zero
trackers, zero accounts, and zero network access.

## Architecture

```
librefiles/
├── engine/                  Rust workspace
│   ├── lf-core/             Pure engine: fs ops, search, hashing (SHA-256/512,
│   │                        CRC-32), archives (ZIP/TAR/TAR.GZ/7z), encoding
│   │                        detection, text/hex support, dupes, APK parsing.
│   │                        Independently testable: `cargo test -p lf-core`.
│   └── lf-jni/              JNI bridge (cdylib `liblibrefiles.so`) — the only
│                            unsafe code is fd handling + ZipCrypto core loop.
├── app-project/             Android app (Java 11 + XML, framework-only, no
│   └── app/src/main/        androidx): dual/single pane browser, text editor,
│                            hex viewer, archive browser, APK inspector,
│                            storage analysis, duplicate finder, themes.
└── scripts/                 build-apk.sh, package-source.sh, check-jni.py
```

## Features

- **Browser:** two independent, equal-width panes in portrait and landscape.
  Switch to single-pane mode in settings. The shared header shows the active
  path. Long-press a file for actions including A → B or B → A transfers.
- **Navigation:** per-pane history and filters, bookmarks, storage overview,
  search, directory comparisons and compact list or grid views. Natural sort
  ignores surrounding spaces in the sort key, not in the actual filename.
- **Thumbnails:** enable **Show thumbnails** from the browser menu or
  Settings → File display. Both panes share the setting and a memory-only
  cache. Images and supported videos load in the background in list or
  grid mode. The default is off. Archive entries and unsupported files keep
  their icons. Video thumbnails require Android 8.1 or later, and document
  provider thumbnails require Android 10 or later and provider support.
- **Files:** create, rename, batch rename, copy, move and delete, with a
  recoverable Trash for supported internal storage. File operations guard
  Android directories, links and backup sidecars. SAF uses user-selected trees;
  content URIs are not treated as native paths.
- **Archives:** browse ZIP, JAR, APK, TAR and GZ in a pane. The bounded
  reader checks paths, links, entry counts, size and compression ratio.
  Extract selected or all entries to a new folder. APK inspection is
  read-only; no APK editing, signing or installation tools are included.
- **Extract to…:** long-press a single local ZIP. Choose a new folder, or
  extract directly into the current directory. A relative path follows the
  selected pane; an absolute path must have an existing parent. Direct
  extraction refuses existing top-level files and folders rather than merging.
  Moving the source to Trash is optional, off by default and conditional on
  successful extraction and source verification.
- **Archive limits:** the app can create ZIP, TAR.GZ and 7z via the native
  engine. The current viewer lists 7z but does not extract it. Encrypted ZIP
  extraction is not supported in the app. Small ordinary ZIPs can be edited
  as a separate copy, not in place.
- **Editors:** format detection, line numbers, syntax highlighting, undo/redo,
  find and replace, encoding and line-ending controls. Save an editable text
  file through a verified .rbs snapshot. Large files use bounded previews.
  The paged hex viewer limits editing to eligible binary files.
- **Editor appearance:** choose a syntax palette independently of the app
  theme. CSS colors are shown inline, including styles in HTML. The editor
  supports horizontal and vertical scrolling, cursor position and optional
  symbol shortcuts. Local HTML preview starts with scripts disabled.
- **Video:** play local files in pane order with seeking, speed controls and
  picture-in-picture on compatible devices.
- **Tools:** checksums, storage analysis, duplicate finder, file properties,
  read-only APK metadata, media and document previews, text comparison and
  SQLite browsing. Light, Dark, True OLED and System themes plus six additional
  themes, 20 accents and configurable list density.

## Building

Linux build requirements: Python 3, stable Rust with the Android ARM64 target,
JDK 17, Gradle 8.7, Android SDK 34 and NDK r26c. Set ANDROID_HOME to the
installed SDK. Set ANDROID_NDK_HOME if the NDK is outside the SDK directory.
For another NDK host, set ANDROID_NDK_HOST_TAG to its prebuilt directory name.

```bash
rustup target add aarch64-linux-android
python3 scripts/check-jni.py
python3 scripts/check-layout.py
bash scripts/test-browser.sh
(cd engine && cargo test --locked -p lf-core)
bash scripts/build-apk.sh
bash scripts/package-source.sh
```

The Gradle project targets API 34. The separate Sketchware Pro project uses
the same Java/XML sources with its own generated resources and API 36 target.
The host checks run without an Android SDK and generate their own test inputs.

The build script compiles the native ARM64 library from source and produces an
unsigned APK. Sign separately with a private key outside this source tree.
The source package intentionally excludes signing credentials and binaries.
See TESTING.md for the on-device release checks.

## Privacy

The app performs no network access, contains no analytics, and requires no
account. Storage access is requested once via the system "All files access"
screen on Android 11+, or the classic permission prompt on older versions;
SAF tree grants come from the user's own picks.

## License

MIT — see LICENSE and THIRD_PARTY_NOTICES.
