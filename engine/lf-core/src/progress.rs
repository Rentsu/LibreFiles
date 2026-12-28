//! Progress reporting.

/// Snapshot of operation progress. Bytes are the primary gauge for large
/// transfers; files give the secondary count.
#[derive(Clone, Copy, Debug, Default)]
pub struct Stats {
    pub files_done: u64,
    pub files_total: u64,
    pub bytes_done: u64,
    pub bytes_total: u64,
}

/// Callback interface for long operations. Implementations live in the JNI
/// layer (forwarding to Java) and in tests (collecting into a Vec).
///
/// `progress` returning `Err(Error::Cancelled)` aborts the whole operation.
pub trait ProgressSink {
    fn progress(&mut self, stats: &Stats) -> crate::Result<()>;
}

/// No-op sink for library users that don't report progress.
pub struct NullSink;

impl ProgressSink for NullSink {
    fn progress(&mut self, _stats: &Stats) -> crate::Result<()> {
        Ok(())
    }
}

/// Sink that cancels after a given number of calls — used by tests to
/// simulate cancellation mid-operation.
pub struct CancelAfter(pub usize);

impl ProgressSink for CancelAfter {
    fn progress(&mut self, _stats: &Stats) -> crate::Result<()> {
        if self.0 == 0 {
            Err(crate::Error::Cancelled)
        } else {
            self.0 -= 1;
            Ok(())
        }
    }
}
