//! File entry model shared by listing, search and archives.

use std::path::PathBuf;

#[derive(Clone, Debug)]
pub struct FileEntry {
    /// File name only (not the full path).
    pub name: String,
    /// Absolute path on the real filesystem.
    pub path: PathBuf,
    pub is_dir: bool,
    /// Size in bytes (0 for directories).
    pub size: u64,
    /// Modification time in epoch milliseconds.
    pub mtime_ms: u64,
    /// True when the name starts with '.'.
    pub hidden: bool,
    /// True when the entry is a symbolic link (never followed for destructive ops).
    pub is_symlink: bool,
    /// Unix permission bits, or 0 when unavailable.
    pub mode: u32,
}

impl FileEntry {
    pub fn from_metadata(path: PathBuf, meta: &std::fs::Metadata, name: String) -> Self {
        use std::os::unix::fs::MetadataExt;
        let is_symlink = meta.file_type().is_symlink();
        let mtime_ms = (meta.modified().ok())
            .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
            .map(|d| d.as_millis() as u64)
            .unwrap_or(0);
        FileEntry {
            hidden: super::util::is_hidden_name(std::ffi::OsStr::new(&name)),
            is_dir: meta.is_dir(),
            size: if meta.is_dir() { 0 } else { meta.len() },
            mtime_ms,
            is_symlink,
            mode: meta.mode(),
            path,
            name,
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SortKey {
    Name,
    Size,
    Mtime,
    Extension,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct SortOptions {
    pub key: SortKey,
    pub reverse: bool,
    pub dirs_first: bool,
}

impl Default for SortOptions {
    fn default() -> Self {
        SortOptions {
            key: SortKey::Name,
            reverse: false,
            dirs_first: true,
        }
    }
}

pub fn sort_entries(entries: &mut [FileEntry], opts: &SortOptions) {
    entries.sort_by(|a, b| {
        if opts.dirs_first && a.is_dir != b.is_dir {
            return if a.is_dir {
                std::cmp::Ordering::Less
            } else {
                std::cmp::Ordering::Greater
            };
        }
        let ord = match opts.key {
            SortKey::Name => super::util::natural_cmp(&a.name, &b.name),
            SortKey::Size => a.size.cmp(&b.size).then_with(|| a.name.cmp(&b.name)),
            SortKey::Mtime => b
                .mtime_ms
                .cmp(&a.mtime_ms)
                .then_with(|| a.name.cmp(&b.name)), // newest first
            SortKey::Extension => a
                .path
                .extension()
                .map(|e| e.to_string_lossy().to_lowercase())
                .cmp(
                    &b.path
                        .extension()
                        .map(|e| e.to_string_lossy().to_lowercase()),
                )
                .then_with(|| super::util::natural_cmp(&a.name, &b.name)),
        };
        if opts.reverse {
            ord.reverse()
        } else {
            ord
        }
    });
}
