//! Archive support: ZIP (read via the `zip` crate, write via our own
//! bounded-memory writer with optional ZipCrypto passwords), TAR, TAR.GZ and
//! 7z (read + create via `sevenz-rust`).
//!
//! Safety model (see `Limits`):
//! * path traversal — every entry name is sanitised and forced under the
//!   destination directory
//! * archive bombs — total uncompressed bytes, per-entry size, entry count and
//!   compression ratio limits
//! * symlinks — never extracted
//! * overwrites — routed through the ConflictResolver, never silent
//! * storage exhaustion — ENOSPC is mapped to a dedicated error

pub mod sevenz;
pub mod targz;
pub mod zipread;
pub mod zipwrite;

use crate::cancel::CancelToken;
use crate::conflicts::ConflictResolver;
use crate::entry::FileEntry;
use crate::error::{Error, Result};
use crate::progress::{ProgressSink, Stats};
use std::path::{Path, PathBuf};

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum ArchiveFormat {
    Zip,
    Tar,
    TarGz,
    Gz,
    SevenZ,
}

impl ArchiveFormat {
    /// Detect by extension, falling back to magic bytes.
    pub fn detect(path: &Path) -> Result<ArchiveFormat> {
        let lower = path
            .extension()
            .map(|e| e.to_string_lossy().to_lowercase())
            .unwrap_or_default();
        let name_lower = path
            .file_name()
            .map(|n| n.to_string_lossy().to_lowercase())
            .unwrap_or_default();
        if lower == "zip" || lower == "apk" || lower == "jar" || name_lower.ends_with(".apk") {
            return Ok(ArchiveFormat::Zip);
        }
        if lower == "gz" {
            if name_lower.ends_with(".tar.gz") || name_lower.ends_with(".tgz") {
                return Ok(ArchiveFormat::TarGz);
            }
            return Ok(ArchiveFormat::Gz);
        }
        if lower == "tgz" {
            return Ok(ArchiveFormat::TarGz);
        }
        if lower == "tar" {
            return Ok(ArchiveFormat::Tar);
        }
        if lower == "7z" {
            return Ok(ArchiveFormat::SevenZ);
        }
        // Magic-byte fallback for extensionless names.
        let mut magic = [0u8; 512];
        if let Ok(mut f) = std::fs::File::open(path) {
            use std::io::Read;
            if let Ok(n) = f.read(&mut magic) {
                if n >= 4 && &magic[..4] == b"PK\x03\x04" {
                    return Ok(ArchiveFormat::Zip);
                }
                if n >= 2 && magic[..2] == [0x1f, 0x8b] {
                    return Ok(ArchiveFormat::TarGz);
                }
                if n >= 6 && &magic[..6] == b"7z\xbc\xaf\x27\x1c" {
                    return Ok(ArchiveFormat::SevenZ);
                }
                // POSIX tar: "ustar" magic at offset 257 of the 512-byte header.
                if n >= 262 && &magic[257..262] == b"ustar" {
                    return Ok(ArchiveFormat::Tar);
                }
            }
        }
        Err(Error::ArchiveFormat(format!(
            "unsupported archive type: {}",
            path.display()
        )))
    }
}

/// One entry in an archive listing.
#[derive(Clone, Debug)]
pub struct ArchiveEntry {
    /// Path inside the archive, forward slashes, no leading '/'.
    pub name: String,
    pub is_dir: bool,
    pub size: u64,
    pub compressed_size: u64,
    pub mtime_ms: u64,
    pub encrypted: bool,
    /// true when the entry is a stored symlink (ZIP external attrs) — never extracted.
    pub is_symlink: bool,
}

/// Safety limits applied on extraction and listing.
#[derive(Clone, Copy, Debug)]
pub struct Limits {
    /// Maximum total uncompressed bytes per extraction run.
    pub max_total_bytes: u64,
    /// Maximum size of a single entry.
    pub max_entry_bytes: u64,
    /// Maximum number of entries extracted per run.
    pub max_entries: u64,
    /// Reject entries whose compression ratio exceeds this when the
    /// compressed size is at least `ratio_min_compressed` (bomb detection).
    pub max_ratio: u64,
    pub ratio_min_compressed: u64,
}

impl Default for Limits {
    fn default() -> Self {
        Limits {
            max_total_bytes: 16 * 1024 * 1024 * 1024, // 16 GiB
            max_entry_bytes: 4 * 1024 * 1024 * 1024,  // 4 GiB
            max_entries: 200_000,
            max_ratio: 2_000,
            ratio_min_compressed: 5 * 1024 * 1024,
        }
    }
}

impl Limits {
    pub fn check_entry(&self, name: &str, uncompressed: u64, compressed: u64) -> Result<()> {
        if uncompressed > self.max_entry_bytes {
            return Err(Error::ArchiveBomb(format!(
                "entry {name} is {} (limit {})",
                crate::util::format_size(uncompressed),
                crate::util::format_size(self.max_entry_bytes)
            )));
        }
        if compressed >= self.ratio_min_compressed
            && uncompressed / compressed.max(1) > self.max_ratio
        {
            return Err(Error::ArchiveBomb(format!(
                "entry {name} compression ratio {} exceeds safety limit",
                uncompressed / compressed.max(1)
            )));
        }
        Ok(())
    }
}

/// Supplies passwords lazily (the UI shows a dialog only when needed).
pub trait PasswordProvider {
    /// Return None to skip the entry (it will be reported as skipped).
    fn password_for(&mut self, archive: &Path) -> Option<String>;
}

/// No passwords: encrypted entries are skipped and reported.
pub struct NoPasswords;

impl PasswordProvider for NoPasswords {
    fn password_for(&mut self, _archive: &Path) -> Option<String> {
        None
    }
}

pub struct ExtractOptions<'a> {
    pub dest_dir: PathBuf,
    /// None = extract everything; Some = extract only these entry names.
    pub only: Option<Vec<String>>,
    pub limits: Limits,
    pub preserve_mtime: bool,
    pub cancel: &'a CancelToken,
    /// Combined progress + conflict + password UI (one borrow).
    pub ui: &'a mut dyn ExtractUi,
}

/// Combined UI for extraction: progress, conflicts and passwords.
pub trait ExtractUi: ProgressSink + ConflictResolver + PasswordProvider {}

impl<T: ProgressSink + ConflictResolver + PasswordProvider> ExtractUi for T {}

/// Combined UI for archive creation.
pub trait CreateUi: ProgressSink + ConflictResolver {}

impl<T: ProgressSink + ConflictResolver> CreateUi for T {}

/// Result of an extraction run.
#[derive(Clone, Debug, Default)]
pub struct ExtractReport {
    pub extracted_files: u64,
    pub extracted_dirs: u64,
    pub skipped_existing: u64,
    pub skipped_encrypted: u64,
    pub bytes_written: u64,
}

/// Build the on-disk destination path for an entry, enforcing containment.
pub fn dest_path_for(dest_dir: &Path, entry_name: &str) -> Result<PathBuf> {
    let safe = crate::util::sanitize_archive_path(entry_name)?;
    Ok(dest_dir.join(safe))
}

/// Overwrite decisions for extraction.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum OverwriteChoice {
    /// Destination doesn't exist or user chose replace.
    Replace,
    /// Skip this entry.
    Skip,
    /// Write to a generated `name (1).ext` path instead.
    Unique,
}

/// Decide overwrite behaviour for an existing destination.
pub fn resolve_overwrite(
    dst: &Path,
    resolver: &mut dyn ConflictResolver,
    standing: &mut Option<crate::conflicts::ConflictDecision>,
    src: &Path,
) -> Result<OverwriteChoice> {
    if !dst.symlink_metadata().is_ok() {
        return Ok(OverwriteChoice::Replace);
    }
    use crate::conflicts::ConflictDecision;
    let decision = match *standing {
        Some(d) => d,
        None => {
            let d = resolver.resolve(src, dst);
            if let Some(collapsed) = crate::conflicts::apply_to_all(d) {
                *standing = Some(collapsed);
            }
            d
        }
    };
    Ok(match decision {
        ConflictDecision::ReplaceAll | ConflictDecision::Replace => OverwriteChoice::Replace,
        ConflictDecision::SkipAll | ConflictDecision::Skip => OverwriteChoice::Skip,
        ConflictDecision::Cancel => return Err(Error::Cancelled),
        ConflictDecision::KeepBothAll | ConflictDecision::KeepBoth => OverwriteChoice::Unique,
    })
}

/// Streaming extraction progress helper shared by format modules.
pub fn report_progress(
    sink: &mut dyn ProgressSink,
    files_done: u64,
    files_total: u64,
    bytes_done: u64,
    bytes_total: u64,
) -> Result<()> {
    sink.progress(&Stats {
        files_done,
        files_total,
        bytes_done,
        bytes_total,
    })
}

/// A minimal interface shared by all format readers so the UI lists any
/// archive uniformly.
pub fn list_archive(
    path: &Path,
    passwords: &mut dyn PasswordProvider,
) -> Result<Vec<ArchiveEntry>> {
    match ArchiveFormat::detect(path)? {
        ArchiveFormat::Zip => zipread::list(path, passwords),
        ArchiveFormat::Tar => targz::list_tar(path),
        ArchiveFormat::TarGz => targz::list_tar_gz(path),
        ArchiveFormat::Gz => Ok(vec![ArchiveEntry {
            name: gz_inner_name(path),
            is_dir: false,
            size: 0, // unknown without decompressing; filled lazily by UI
            compressed_size: 0,
            mtime_ms: 0,
            encrypted: false,
            is_symlink: false,
        }]),
        ArchiveFormat::SevenZ => sevenz::list(path, passwords),
    }
}

fn gz_inner_name(path: &Path) -> String {
    let name = path
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_default();
    name.strip_suffix(".gz")
        .map(|s| s.to_string())
        .unwrap_or_else(|| format!("{name}.out"))
}

pub fn extract_archive(path: &Path, opts: ExtractOptions<'_>) -> Result<ExtractReport> {
    match ArchiveFormat::detect(path)? {
        ArchiveFormat::Zip => zipread::extract(path, opts),
        ArchiveFormat::Tar => targz::extract_tar(path, opts),
        ArchiveFormat::TarGz => targz::extract_tar_gz(path, opts),
        ArchiveFormat::Gz => targz::extract_gz(path, opts),
        ArchiveFormat::SevenZ => sevenz::extract(path, opts),
    }
}

/// Create an archive from `sources` (files and/or directories).
#[allow(clippy::too_many_arguments)]
pub fn create_archive(
    format: ArchiveFormat,
    sources: &[PathBuf],
    dest: &Path,
    deflate_level: u8,
    password: Option<&str>,
    cancel: &CancelToken,
    ui: &mut dyn CreateUi,
) -> Result<crate::copymove::OpSummary> {
    if dest.symlink_metadata().is_ok() {
        match ui.resolve(dest, dest) {
            crate::conflicts::ConflictDecision::Replace => {
                std::fs::remove_file(dest).map_err(|e| Error::io(e, dest))?;
            }
            crate::conflicts::ConflictDecision::Cancel => return Err(Error::Cancelled),
            _ => return Err(Error::Exists(dest.to_path_buf())),
        }
    }
    match format {
        ArchiveFormat::Zip => zipwrite::create(sources, dest, deflate_level, password, cancel, ui),
        ArchiveFormat::TarGz => targz::create_tar_gz(sources, dest, deflate_level, cancel, ui),
        ArchiveFormat::Tar => targz::create_tar(sources, dest, cancel, ui),
        ArchiveFormat::SevenZ => sevenz::create(sources, dest, password, cancel, ui),
        ArchiveFormat::Gz => Err(Error::invalid(
            "single-file gzip creation: compress one file at a time",
        )),
    }
}

/// Convert FileEntry-ish info from listing into display metadata (shared helper).
pub fn entries_summary(entries: &[ArchiveEntry]) -> (u64, u64) {
    let files = entries.iter().filter(|e| !e.is_dir).count() as u64;
    let bytes = entries.iter().filter(|e| !e.is_dir).map(|e| e.size).sum();
    (files, bytes)
}

/// Used by UI to decide whether to offer extraction of a FileEntry that is
/// actually an archive on disk.
pub fn looks_like_archive(e: &FileEntry) -> bool {
    if e.is_dir {
        return false;
    }
    ArchiveFormat::detect(&e.path).is_ok()
}

#[cfg(test)]
pub(crate) mod testui {
    //! Shared stub UI for archive tests.

    use crate::archive::PasswordProvider;
    use crate::conflicts::{ConflictDecision, ConflictResolver};
    use crate::progress::{ProgressSink, Stats};
    use std::path::Path;

    pub struct TestUi {
        pub decision: ConflictDecision,
        pub password: Option<String>,
    }

    impl TestUi {
        pub fn new(decision: ConflictDecision) -> Self {
            TestUi {
                decision,
                password: None,
            }
        }
    }

    impl ProgressSink for TestUi {
        fn progress(&mut self, _stats: &Stats) -> crate::Result<()> {
            Ok(())
        }
    }

    impl ConflictResolver for TestUi {
        fn resolve(&mut self, _src: &Path, _dst: &Path) -> ConflictDecision {
            self.decision
        }
    }

    impl PasswordProvider for TestUi {
        fn password_for(&mut self, _archive: &Path) -> Option<String> {
            self.password.clone()
        }
    }
}
