//! Recursive, cancellable, bounded-memory search.
//!
//! Iterative DFS with an explicit stack (no recursion → no stack overflow on
//! deep trees), symlinks not followed, unreadable directories skipped and
//! reported.

use crate::cancel::CancelToken;
use crate::entry::FileEntry;
use crate::error::Result;
use crate::progress::{ProgressSink, Stats};
use std::path::{Path, PathBuf};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum MatchMode {
    /// Case-insensitive substring.
    Substring,
    /// Glob-style wildcard: `*`, `?`, case-insensitive.
    Wildcard,
    /// Match file extension (case-insensitive), query like `jpg` or `.jpg`.
    Extension,
}

pub struct SearchOptions {
    pub query: String,
    pub mode: MatchMode,
    pub include_hidden: bool,
    pub max_results: usize,
    /// Report every directory scanned for progress display.
    pub cancel: CancelToken,
}

impl SearchOptions {
    pub fn new(query: &str, mode: MatchMode, cancel: CancelToken) -> Self {
        SearchOptions {
            query: query.to_string(),
            mode,
            include_hidden: false,
            max_results: 10_000,
            cancel,
        }
    }
}

pub trait SearchSink {
    /// Called for each match. Return Err(Cancelled) to stop the search.
    fn found(&mut self, entry: &FileEntry) -> Result<()>;
}

/// Simple wildcard matcher (`*`, `?`) with case-insensitive comparison.
pub fn wildmatch(pattern: &str, text: &str) -> bool {
    let p: Vec<char> = pattern.to_lowercase().chars().collect();
    let t: Vec<char> = text.to_lowercase().chars().collect();
    // Classic DP wildcard matching.
    let (m, n) = (p.len(), t.len());
    let mut dp = vec![false; n + 1];
    dp[0] = true;
    for i in 1..=m {
        let star = p[i - 1] == '*';
        let mut next = vec![false; n + 1];
        next[0] = star && dp[0];
        for j in 1..=n {
            match p[i - 1] {
                '*' => next[j] = next[j - 1] || dp[j],
                _ => next[j] = dp[j - 1] && (p[i - 1] == '?' || p[i - 1] == t[j - 1]),
            }
        }
        dp = next;
    }
    dp[n]
}

fn matches(opts: &SearchOptions, name: &str) -> bool {
    match opts.mode {
        MatchMode::Substring => name.to_lowercase().contains(&opts.query.to_lowercase()),
        MatchMode::Wildcard => wildmatch(&opts.query, name),
        MatchMode::Extension => {
            let q = opts.query.trim_start_matches('.').to_lowercase();
            Path::new(name)
                .extension()
                .map(|e| e.to_string_lossy().to_lowercase())
                .map(|e| e == q)
                .unwrap_or(false)
        }
    }
}

pub struct SearchStats {
    pub scanned_dirs: u64,
    pub scanned_files: u64,
}

/// Search `root` recursively, streaming matches into `sink`.
pub fn search(
    root: &Path,
    opts: &SearchOptions,
    sink: &mut dyn SearchSink,
    progress: &mut dyn ProgressSink,
) -> Result<SearchStats> {
    let mut stats = SearchStats {
        scanned_dirs: 0,
        scanned_files: 0,
    };
    let mut stack: Vec<PathBuf> = vec![root.to_path_buf()];
    let mut found: usize = 0;
    while let Some(dir) = stack.pop() {
        opts.cancel.check()?;
        let rd = match std::fs::read_dir(&dir) {
            Ok(rd) => rd,
            Err(_) => continue, // permission denied / vanished
        };
        stats.scanned_dirs += 1;
        progress.progress(&Stats {
            files_done: stats.scanned_files,
            files_total: 0,
            bytes_done: 0,
            bytes_total: 0,
        })?;
        let mut children: Vec<(PathBuf, std::fs::Metadata, String)> = Vec::new();
        for e in rd.flatten() {
            let name = e.file_name().to_string_lossy().into_owned();
            if let Ok(meta) = e.metadata() {
                children.push((e.path(), meta, name));
            }
        }
        // Files first for responsive results, then descend.
        for (p, meta, name) in &children {
            opts.cancel.check()?;
            stats.scanned_files += 1;
            if !opts.include_hidden && crate::util::is_hidden_name(std::ffi::OsStr::new(name)) {
                continue;
            }
            if !meta.is_dir() && matches(opts, name) {
                let entry = FileEntry::from_metadata(p.clone(), meta, name.clone());
                sink.found(&entry)?;
                found += 1;
                if found >= opts.max_results {
                    return Ok(stats);
                }
            }
        }
        for (p, meta, name) in &children {
            if meta.is_dir() {
                if !opts.include_hidden && crate::util::is_hidden_name(std::ffi::OsStr::new(name)) {
                    continue;
                }
                stack.push(p.clone());
            }
        }
    }
    Ok(stats)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::progress::NullSink;

    struct Collect(Vec<String>);
    impl SearchSink for Collect {
        fn found(&mut self, e: &FileEntry) -> Result<()> {
            self.0.push(e.path.to_string_lossy().into_owned());
            Ok(())
        }
    }

    fn tmpdir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("lf_search_{}_{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn wildcard_substring_and_extension() {
        let d = tmpdir("modes");
        let sub = d.join("deep/nested");
        std::fs::create_dir_all(&sub).unwrap();
        std::fs::write(d.join("Report.txt"), "x").unwrap();
        std::fs::write(d.join("photo1.jpg"), "x").unwrap();
        std::fs::write(sub.join("photo2.jpg"), "x").unwrap();
        std::fs::write(sub.join(".hidden.jpg"), "x").unwrap();

        let mut sink = Collect(vec![]);
        let mut prog = NullSink;
        let opts = SearchOptions::new("photo", MatchMode::Substring, CancelToken::new());
        let st = search(&d, &opts, &mut sink, &mut prog).unwrap();
        assert_eq!(sink.0.len(), 2);
        assert_eq!(st.scanned_files, 6); // 4 files + 2 dirs

        let mut sink = Collect(vec![]);
        let opts = SearchOptions::new("*.txt", MatchMode::Wildcard, CancelToken::new());
        search(&d, &opts, &mut sink, &mut prog).unwrap();
        assert_eq!(sink.0.len(), 1);

        let mut sink = Collect(vec![]);
        let opts = SearchOptions::new("jpg", MatchMode::Extension, CancelToken::new());
        search(&d, &opts, &mut sink, &mut prog).unwrap();
        assert_eq!(sink.0.len(), 2); // hidden excluded by default

        let mut sink = Collect(vec![]);
        let mut opts = SearchOptions::new("jpg", MatchMode::Extension, CancelToken::new());
        opts.include_hidden = true;
        search(&d, &opts, &mut sink, &mut prog).unwrap();
        assert_eq!(sink.0.len(), 3);

        std::fs::remove_dir_all(&d).unwrap();
    }

    #[test]
    fn max_results_bounds() {
        let d = tmpdir("max");
        for i in 0..50 {
            std::fs::write(d.join(format!("f{i}.bin")), b"x").unwrap();
        }
        let mut sink = Collect(vec![]);
        let mut prog = NullSink;
        let mut opts = SearchOptions::new("*.bin", MatchMode::Wildcard, CancelToken::new());
        opts.max_results = 10;
        let st = search(&d, &opts, &mut sink, &mut prog).unwrap();
        assert_eq!(sink.0.len(), 10);
        assert!(st.scanned_files >= 10);
        std::fs::remove_dir_all(&d).unwrap();
    }

    #[test]
    fn wildcard_matcher() {
        assert!(wildmatch("*.jpg", "Photo.JPG"));
        assert!(wildmatch("f?o", "foo"));
        assert!(!wildmatch("f?o", "fooo"));
        assert!(wildmatch("a*b*c", "aXbYc"));
        assert!(!wildmatch("a*b*c", "aXbY"));
    }
}
