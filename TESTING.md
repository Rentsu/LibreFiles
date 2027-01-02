# Browser and stability checks

Use a disposable test directory. Do not run destructive tests on real files.
The source archive has no prebuilt native library or signing key.

## GitHub Actions

[Source checks](.github/workflows/checks.yml) runs on pushes and pull requests
to `main`, or manually from the Actions tab. It runs the three host checks
below, links Android resources and compiles Java with JDK 17 and Gradle 8.7.
It does not assemble or sign an APK, build the Rust engine, or run device tests.

To run the same Android checks locally with SDK 34 and Gradle 8.7 installed:

```sh
(cd app-project && gradle --no-daemon :app:processDebugResources :app:compileDebugJavaWithJavac)
```

## Host checks

The layout check parses XML and checks local resources and browser bindings.
It is not an Android build, a screenshot test or a substitute for device QA.

```sh
python3 scripts/check-jni.py
python3 scripts/check-layout.py
bash scripts/test-browser.sh
(cd engine && cargo test --locked -p lf-core)
(cd engine && cargo check --locked -p lf-jni)
bash scripts/build-apk.sh
```

The Python script compares source declarations, JNI argument and return types,
and model constructor descriptors. It does not check the runtime class loader.
The unsigned release output is not an installable app. For a local debug build,
after the native library is built, run `(cd app-project && gradle assembleDebug)`.

The browser script runs the JVM suites in a temporary directory and creates
synthetic ZIP, TAR, GZ, XML and text fixtures using Python's standard library.
Run it as an ordinary user so permission-denied checks are meaningful.
No APK is built by these tests.
The device tests below require a separate Android build.

## Android smoke tests

- In a folder containing images, videos and a corrupt image, toggle **Show
  thumbnails** from the browser menu. Check both panes in list and grid
  mode. Scroll quickly, turn it off while loading and confirm that no stale
  preview replaces an icon. Restart and verify the setting in File display.
- Open an HTML file with a CSS hex color and a long line. Scroll in both
  directions without moving the caret, change the syntax palette and verify
  the preview shows the current text with JavaScript off by default.
- Open a local video, seek at either end, switch files and try picture-in-
  picture on supported devices. Check that returning to the browser stops playback.
- Revoke access to a test SAF tree and refresh its pane. Expect an error
  instead of a crash or stale entries. Check the other pane is still usable.
- Open two different folders. Change Sort by in either pane. Verify both update,
  folders stay first, and an active filter is retained. Repeat for an SAF tree.
  Check the saved sort choice after restarting the app.
- In pane B, use Go to folder with an absolute directory path containing spaces.
  Verify pane A stays unchanged and Back returns to the previous location.
  Try a file, missing path, relative path and content URI. Each should show
  an error and leave the dialog open. Test both the button and keyboard Go.
- Visit folders A, B, C, then B. Check Recents shows B, C, A with no duplicate B.

- Open two folders and filter pane B by a name fragment, then by `*.zip`.
  Verify the count, list/grid parity, and that pane A stays unchanged. Clear
  the filter and verify the full listing returns. Reload while filtered.
- Select one result, invert the selection, then use Select all visible. Verify
  nonmatching items are never selected. Change the query to clear selection.
- Copy paths for several local entries and paste into a text editor. Verify
  one path per line, in selection order, and no change to the file clipboard.
- Use Back and Forward on pane B, then navigate to a different folder. Forward
  should be disabled. Start recursive search in B and check Back returns to
  that folder rather than changing pane A.

- At 320dp, 599dp, 600dp and tablet widths, check both pane modes. Dual panes
  should stay side by side at equal widths. Rotate and resize with different
  directories open; check that
  history, selections, filters and the active pane survive.
- Tap A or B without opening a file. Verify Back, Up, Filter and the Paste
  label target that pane. Switch to single pane and verify the label and
  actions target A. Test a non-local destination with the picker.
- Check long names, empty folders, no matches, grid/list switching and
  selected rows in Light, Dark and OLED. Repeat at 200% font size and
  with TalkBack. Verify the Settings controls and dialogs are reachable
  with the keyboard visible.
- Open a directory and a ZIP with files and subdirectories. Check names, sizes
  and modification times. Navigate rapidly and ensure an old listing never
  replaces a newer one.
- Long-press a local ZIP. Try **Extract here**, a new folder and **Use other
  pane** from both sides. Check the path preview and confirm that an existing
  file or folder blocks extraction without merging. Cancel midway and verify
  the ZIP remains and incomplete output is removed.
- On supported internal storage, opt into moving the ZIP to Trash. Restore it
  and compare checksums. Verify a failed extraction never moves the original.
- Confirm the main toolbar exposes the menu. In dual-pane mode, navigate pane B.
  Verify Back and Paste use the active pane. Repeat in single-pane mode.
- Copy and move two files with the same name but different contents. Keep Both
  must preserve the original and create one suffixed copy. Try Apply to all.
  Repeat with copy verification on and off.
- Move a file into its own folder and choose Replace. Expect an error with the
  original unchanged. Reject a folder destination inside the source tree.
- Cancel a large transfer. Check for temporary files and verify that the
  clipboard remains available and Done is not shown. For a partially completed
  batch, inspect both directories before retrying; there is no batch rollback.
- Share one disposable file. Verify the recipient can read only the granted
  URI, cannot write or delete it, and an unrelated app cannot open it.
- Open the internal text and hex editors from the browser. They are deliberately
  not exposed to external intents with raw path extras.
