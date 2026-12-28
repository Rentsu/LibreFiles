# Third-party notices

LibreFiles application code is original (MIT). The Rust engine builds on the
following crates, each under MIT or Apache-2.0 (both licenses permit
inclusion; full texts ship in the Cargo registry under
`~/.cargo/registry/` or via `cargo metadata`):

| Crate | Version | License | Use |
|---|---|---|---|
| sha2 | 0.10 | MIT OR Apache-2.0 | SHA-256/512 |
| flate2 (miniz_oxide backend) | 1.0 | MIT OR Apache-2.0 | DEFLATE/GZIP |
| tar | 0.4 | MIT OR Apache-2.0 | TAR read/write |
| zip | 2.6 | MIT | ZIP read (incl. AES via aes-crypto) |
| sevenz-rust2 | 0.30 | Apache-2.0 | 7z read/write (LZMA, AES-256) |
| encoding_rs | 0.8 | (Apache-2.0 OR MIT) | legacy text encodings |
| jni | 0.21 | MIT OR Apache-2.0 | JNI bindings |

The Android app uses only the Android framework (Apache-2.0, part of the
platform). No other third-party code is included. All licenses are preserved
per their terms; no dependency licenses were removed.
