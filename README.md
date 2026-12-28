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
│                            hex editor, archive browser, APK inspector,
│                            storage analysis, duplicate finder, themes.
└── scripts/                 build-apk.sh, package-source.sh, check-jni.py
```

## Features

- Single-pane or dual-pane browsing with independent history, selection and
  breadcrumbs. Dual pane defaults to on for tablets (smallest width ≥ 600dp).
  When enabled, panes sit side by side at 600dp of available width or more
  and stack below that. Tap A or B to choose the target for Back and Paste.
- List and grid views with selection checkmarks, file-type icons, and
  distinct empty-folder and no-results messages.
- Copy / move / rename / delete / new folder, batch rename with live preview
  and collision detection, multi-select with contextual actions
- Conflict resolution: skip / replace / keep both / cancel + apply-to-all
- Per-pane folder filter: type a name fragment or a suffix such as `*.zip`.
  The filter uses loaded entries only. Recursive search is a separate action.
- Select all visible files and folders, invert the visible selection, or copy
  selected local paths as plain text, one per line, to the Android clipboard.
- Sort by name, size, modified time or extension in either direction.
  Both panes use the same saved order. Folders stay first.
- Go to folder opens an absolute local directory path in the active pane.
- Recursive search (substring, wildcard, extension), hidden files
- Verified copies: temp file → fsync → CRC-32 re-read verify → atomic rename;
  moves delete sources only after verification
- Archives: browse/extract ZIP (incl. AES + ZipCrypto), TAR, TAR.GZ, 7z
  (incl. AES-256 passwords); create ZIP (store/deflate, ZipCrypto passwords),
  TAR.GZ, 7z; path-traversal, archive-bomb, symlink and budget protections
- Checksums: SHA-256 / SHA-512 / CRC-32 (single + batch)
- Text editor: line numbers, syntax highlighting, undo/redo, find/replace,
  go-to-line, encoding detect/convert (UTF-8/16/32, Shift_JIS, GB18030, Big5,
  EUC-JP, EUC-KR, windows-1251/1252), wrap toggle, font size, unsaved warning;
  files > 8 MiB open read-only in a paged viewer
- Hex editor: paged 16-byte rows, hex/ascii search, go-to offset, overwrite
  editing with `.hexbak` backup and fsync
- APK inspector: binary-XML manifest parser (pure Rust), permissions,
  components, ABIs, signature entries, CRC integrity, certificates (v1/JAR via
  platform CertificateFactory), SHA-256
- Storage analysis (per-extension breakdown, largest files) and duplicate
  finder (size → prefix → SHA-256 funnel)
- SAF via ACTION_OPEN_DOCUMENT_TREE with persisted grants; MediaStore-backed
  recents; file descriptors (`hashStreamFd`, `copyFdToFile`, `copyPathToFd`)
  for content URIs — content URIs are never treated as paths
- Themes: Light / Dark / True OLED (#000000) / System + 6 accent colors
- Storage roots: internal storage, secondary volumes, added SAF trees,
  bookmarks, recents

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
