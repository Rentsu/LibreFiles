//! lf-core: the LibreFiles engine.
//!
//! Pure Rust, platform independent, no JNI code here. Everything is designed
//! around three primitives that the Android layer drives:
//!
//! * [`CancelToken`] — cooperative cancellation shared with the UI.
//! * [`ProgressSink`] — progress callbacks (bytes, files, current item).
//! * [`ConflictResolver`] — interactive overwrite decisions.
//!
//! Large operations use bounded memory (fixed-size buffers), verify writes
//! before destroying sources, and never follow symlinks during destructive
//! walks.

pub mod analyze;
pub mod apk;
pub mod archive;
pub mod batchrename;
pub mod cancel;
pub mod conflicts;
pub mod copymove;
pub mod dups;
pub mod encoding;
pub mod entry;
pub mod error;
pub mod hash;
pub mod hex;
pub mod listing;
pub mod progress;
pub mod search;
pub mod textdoc;
pub mod util;

pub use cancel::CancelToken;
pub use conflicts::{ConflictDecision, ConflictResolver};
pub use entry::FileEntry;
pub use error::{Error, Result};
pub use progress::{ProgressSink, Stats};

/// Streaming buffer used by every copy/read loop (1 MiB).
pub const STREAM_BUF: usize = 1 << 20;

/// Engine version, reported to the UI.
pub const VERSION: &str = env!("CARGO_PKG_VERSION");
