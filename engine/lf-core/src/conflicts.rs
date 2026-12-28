//! Conflict handling for copy/move/extract.

use std::path::Path;

/// What to do when a destination already exists.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ConflictDecision {
    Skip,
    Replace,
    KeepBoth,
    Cancel,
    /// Answers with "remember" semantics for the rest of the batch.
    SkipAll,
    ReplaceAll,
    KeepBothAll,
}

/// Resolves overwrite conflicts interactively. The JNI implementation shows a
/// dialog on the UI thread and blocks the worker thread; tests use a stub.
pub trait ConflictResolver {
    /// Called only when the destination exists and no standing
    /// "apply to all" decision covers it.
    fn resolve(&mut self, src: &Path, dst: &Path) -> ConflictDecision;
}

/// Static policy resolver for non-interactive runs (tests, silent APIs).
#[derive(Clone, Copy, Debug)]
pub struct PolicyResolver {
    /// Repeated SkipAll / ReplaceAll / KeepBothAll collapse to this.
    pub standing: Option<ConflictDecision>,
}

impl PolicyResolver {
    pub fn new(standing: ConflictDecision) -> Self {
        PolicyResolver {
            standing: Some(standing),
        }
    }
}

impl ConflictResolver for PolicyResolver {
    fn resolve(&mut self, _src: &Path, _dst: &Path) -> ConflictDecision {
        self.standing.unwrap_or(ConflictDecision::Skip)
    }
}

/// Collapse "apply to all" answers into a standing decision.
/// Returns None if the decision is per-file only.
pub fn apply_to_all(d: ConflictDecision) -> Option<ConflictDecision> {
    match d {
        ConflictDecision::SkipAll => Some(ConflictDecision::Skip),
        ConflictDecision::ReplaceAll => Some(ConflictDecision::Replace),
        ConflictDecision::KeepBothAll => Some(ConflictDecision::KeepBoth),
        _ => None,
    }
}
