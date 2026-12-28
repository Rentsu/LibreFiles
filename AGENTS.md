# AGENTS.md

Guidance for working on this repository.

- Rust engine (`engine/lf-core`) must stay platform-independent and testable
  without Android: no JNI imports there; every new engine function needs unit
  tests (`cargo test -p lf-core`).
- JNI lives only in `engine/lf-jni`. Native method signatures must match
  `io.librefiles.app.engine.NativeEngine` exactly (checked manually at both
  ends; keep them in sync).
- Android app is framework-only Java 11 + XML: no androidx, no third-party
  libraries, anonymous listener classes (no lambdas).
- Data integrity rules: temp file + fsync + verify + atomic rename; never
  silently overwrite; content URIs are never passed to Rust as paths.
- Archive safety: every extraction goes through `util::sanitize_archive_path`,
  `Limits` (bomb/size/budget), symlink rejection, and the conflict resolver.
- Style: `cargo fmt` + `cargo clippy` must stay clean; benchmark before
  optimizing; KISS/DRY/YAGNI.
