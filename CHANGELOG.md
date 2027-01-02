# Changelog

## Unreleased — file previews and editor

- Add optional image and video thumbnails for both panes and layouts.
- Improve editor scrolling and cursor handling, add syntax palettes and
  CSS color previews, and size the offline HTML preview to the viewport.
- Add the local video player and picture-in-picture support.
- Show a file and folder summary before deletion; recheck the selection
  before moving it to Trash. Add host regression checks for the viewers.

## Unreleased — dual-pane browser and safe extraction

- Sync the Android Java/XML source with the Sketchware ARM64 project. Keep
  both panes side by side and move storage tools to the drawer.
- Add in-pane archive navigation and a ZIP extraction dialog with direct,
  new-folder and other-pane destinations. Refuse collisions and offer
  recoverable source removal only after successful extraction.
- Add format-based opening, verified text backups, compact rows, editor and
  viewer improvements, and additional file tools and themes.
- Limit legacy storage permissions to API 29 and remove broad package visibility.
- Run host regression tests with temporary fixtures. The Rust engine is unchanged.

## Unreleased — source verification

- Run browser, layout and JNI checks on GitHub Actions. Compile Android
  resources and Java without assembling an APK.
- Use the Gradle namespace as the single source of the app package.
- Route missing SAF folders through the browser's existing read-error handler.

## Unreleased — responsive browser

- Arrange dual panes by available width without reloading folders on rotation.
  Show the active pane and name the Paste destination.
- Improve list and grid readability, file icons, touch targets, selection
  markers, breadcrumb navigation and empty states.
- Use scrollable settings controls and dialog layouts. Fix light-theme
  contrast and keep OLED backgrounds black.
- Add a host check for resource references and browser layout bindings.

## Unreleased — navigation and sorting

- Add Sort by for name, size, modification time and extension. Both panes
  share the saved order, with folders first. Keep the current filter on reload.
- Open a readable local directory by its absolute path in the active pane.
  Invalid paths keep the dialog open without changing navigation history.
- Keep the newest folder first in Recents without reversing earlier entries.
- Add host checks for sort options and local directory validation.

## Unreleased — browser features

- Filter loaded folder entries by name or suffix in each pane. Show the result
  count and clear selection when the query changes.
- Add Forward, invert visible selection and copy selected local paths as text.
- Keep recursive search results in the originating pane. Back returns to the
  search folder. Avoid sharing selection actions between panes.
- Add host-side Java tests for filtering and selection without an Android SDK.

## Unreleased — stability patch

- Restrict file sharing to granted, read-only URIs. Keep path-based editors internal.
- Align JNI package names and model constructors. Add a static contract check.
- Resolve conflicts before writing; guard self-transfers and clean temporary
  files on failure. Preserve skipped children and never descend through links
  during recursive deletion.
- Retain the clipboard after incomplete transfers. Use the active pane for Back
  and Paste, and create conflict dialog buttons before showing the dialog.
- Expose browser actions in a native toolbar and load local directories off the UI thread.
- Remove bundled signing credentials and stale binaries. Build from source
  using the local SDK/NDK and package only source files.

## 1.0.0 — 2026-12-25

Initial release.

- Rust engine: file operations with verified/atomic writes, recursive search,
  SHA-256/SHA-512/CRC-32 hashing, duplicate detection, storage analysis,
  batch rename, encoding detection (12 encodings), text/hex primitives,
  ZIP (read incl. AES, write incl. ZipCrypto), TAR/TAR.GZ, 7z (read incl.
  AES-256, write), AXML/APK manifest parser.
- JNI bridge with cancellation tokens, progress/conflict/password callbacks.
- Android app: dual/single-pane browser, breadcrumbs, bookmarks, recents,
  SAF trees, text editor, hex editor, archive browser, APK inspector,
  storage analysis, duplicate finder, themes (Light/Dark/OLED/System) with
  six accents.
- 52 automated engine tests (unit + Python-zipfile interop), rustfmt/clippy
  clean.
