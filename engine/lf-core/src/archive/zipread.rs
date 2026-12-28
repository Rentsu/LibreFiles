//! ZIP reading (list + extract) via the `zip` crate with engine safety rules.

use super::{
    dest_path_for, resolve_overwrite, ArchiveEntry, ExtractOptions, ExtractReport, OverwriteChoice,
};
use crate::error::{Error, Result};
use std::fs::File;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};

/// Re-export so the JNI layer can name `ZipArchive` without a direct dep.
pub use zip::ZipArchive;

fn open_archive(path: &Path) -> Result<zip::ZipArchive<File>> {
    let f = File::open(path).map_err(|e| {
        if e.kind() == std::io::ErrorKind::NotFound {
            Error::NotFound(path.to_path_buf())
        } else {
            Error::io(e, path)
        }
    })?;
    let archive = zip::ZipArchive::new(f)?;
    Ok(archive)
}

/// Open an already-open file handle as a zip archive (JNI: APK inspection).
pub fn open_archive_handle(f: File) -> Result<ZipArchive<File>> {
    let archive = zip::ZipArchive::new(f)?;
    Ok(archive)
}

fn to_entry(file: &zip::read::ZipFile<'_, File>) -> ArchiveEntry {
    let mtime_ms = file.last_modified().map(|dt| {
        let days = super::super::util::days_from_civil(
            dt.year() as i32,
            dt.month() as u32,
            dt.day() as u32,
        );
        let secs = days * 86_400
            + (dt.hour() as i64) * 3600
            + (dt.minute() as i64) * 60
            + dt.second() as i64;
        (secs * 1000).max(0) as u64
    });
    let mode = file.unix_mode();
    let is_symlink = mode.map(|m| m & 0o170_000 == 0o120_000).unwrap_or(false);
    ArchiveEntry {
        name: file.name().to_string(),
        is_dir: file.is_dir(),
        size: file.size(),
        compressed_size: file.compressed_size(),
        mtime_ms: mtime_ms.unwrap_or(0),
        encrypted: file.encrypted(),
        is_symlink,
    }
}

pub fn list(
    path: &Path,
    _passwords: &mut dyn super::PasswordProvider,
) -> Result<Vec<ArchiveEntry>> {
    let mut archive = open_archive(path)?;
    let mut out = Vec::with_capacity(archive.len());
    for i in 0..archive.len() {
        let file = archive.by_index_raw(i)?;
        out.push(to_entry(&file));
    }
    Ok(out)
}

fn is_zip_invalid_password(e: &zip::result::ZipError) -> bool {
    matches!(e, zip::result::ZipError::InvalidPassword)
}

pub fn extract(path: &Path, mut opts: ExtractOptions<'_>) -> Result<ExtractReport> {
    if !opts.dest_dir.is_dir() {
        std::fs::create_dir_all(&opts.dest_dir).map_err(|e| Error::io(e, &opts.dest_dir))?;
    }
    let mut archive = open_archive(path)?;
    let mut report = ExtractReport::default();
    let mut standing: Option<crate::conflicts::ConflictDecision> = None;
    let mut password_cache: Option<String> = None;
    let mut total_bytes_budget = opts.limits.max_total_bytes;
    let total_entries = archive.len() as u64;

    let mut index: u64 = 0;
    while (index as usize) < archive.len() {
        opts.cancel.check()?;
        let meta = {
            let file = archive.by_index_raw(index as usize)?;
            super::ArchiveEntry {
                name: file.name().to_string(),
                is_dir: file.is_dir(),
                size: file.size(),
                compressed_size: file.compressed_size(),
                mtime_ms: 0,
                encrypted: file.encrypted(),
                is_symlink: file
                    .unix_mode()
                    .map(|m| m & 0o170_000 == 0o120_000)
                    .unwrap_or(false),
            }
        };
        index += 1;
        report_extract_one(
            path,
            &mut archive,
            &meta,
            index,
            total_entries,
            &mut opts,
            &mut report,
            &mut standing,
            &mut password_cache,
            &mut total_bytes_budget,
        )?;
    }
    Ok(report)
}

#[allow(clippy::too_many_arguments)]
fn report_extract_one(
    archive_path: &Path,
    archive: &mut zip::ZipArchive<File>,
    meta: &super::ArchiveEntry,
    index: u64,
    total_entries: u64,
    opts: &mut ExtractOptions<'_>,
    report: &mut ExtractReport,
    standing: &mut Option<crate::conflicts::ConflictDecision>,
    password_cache: &mut Option<String>,
    budget: &mut u64,
) -> Result<()> {
    // Sub-set selection.
    if let Some(only) = &opts.only {
        if !only.iter().any(|n| n == &meta.name) {
            return Ok(());
        }
    }
    // Safety: symlinks are never extracted.
    if meta.is_symlink {
        return Ok(());
    }
    opts.limits
        .check_entry(&meta.name, meta.size, meta.compressed_size)?;

    let dst = dest_path_for(&opts.dest_dir, &meta.name)?;
    if meta.is_dir {
        std::fs::create_dir_all(&dst).map_err(|e| Error::io(e, &dst))?;
        report.extracted_dirs += 1;
        return Ok(());
    }
    if let Some(parent) = dst.parent() {
        std::fs::create_dir_all(parent).map_err(|e| Error::io(e, parent))?;
    }

    match resolve_overwrite(&dst, opts.ui, standing, archive_path)? {
        OverwriteChoice::Skip => {
            report.skipped_existing += 1;
            Ok(())
        }
        OverwriteChoice::Unique => {
            let alt =
                crate::util::unique_name(dst.parent().unwrap_or_else(|| Path::new("/")), &dst);
            write_zip_entry(
                archive,
                &meta.name,
                &alt,
                index,
                total_entries,
                archive_path,
                opts,
                report,
                password_cache,
                budget,
            )
        }
        OverwriteChoice::Replace => write_zip_entry(
            archive,
            &meta.name,
            &dst,
            index,
            total_entries,
            archive_path,
            opts,
            report,
            password_cache,
            budget,
        ),
    }
}

#[allow(clippy::too_many_arguments)]
fn write_zip_entry(
    archive: &mut zip::ZipArchive<File>,
    name: &str,
    dst: &Path,
    index: u64,
    total_entries: u64,
    archive_path: &Path,
    opts: &mut ExtractOptions<'_>,
    report: &mut ExtractReport,
    password_cache: &mut Option<String>,
    budget: &mut u64,
) -> Result<()> {
    // Temp file lives in the destination directory so the final rename stays
    // on the same filesystem (atomic).
    let tmp_path: PathBuf = match dst.file_name() {
        Some(file_name) => dst.with_file_name(format!(".{}.lfext", file_name.to_string_lossy())),
        None => dst.with_extension("lfext"),
    };

    let mut opened = open_zip_entry(
        archive,
        name,
        index,
        total_entries,
        archive_path,
        opts,
        report,
        password_cache,
    )?;
    let size = opened.size();
    if size > *budget {
        return Err(Error::ArchiveBomb(format!(
            "extraction budget exhausted at entry {name}"
        )));
    }

    let mut out = std::fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&tmp_path)
        .map_err(|e| Error::io(e, &tmp_path))?;
    let mut buf = vec![0u8; crate::STREAM_BUF];
    let mut written: u64 = 0;
    loop {
        opts.cancel.check()?;
        let n = opened
            .read(&mut buf)
            .map_err(|e| Error::io(e, archive_path))?;
        if n == 0 {
            break;
        }
        written += n as u64;
        if written > size || written > opts.limits.max_entry_bytes || written > *budget {
            drop(out);
            let _ = std::fs::remove_file(&tmp_path);
            return Err(Error::ArchiveBomb(format!(
                "entry {name} decompressed beyond declared size"
            )));
        }
        out.write_all(&buf[..n])
            .map_err(|e| Error::io(e, &tmp_path))?;
        super::report_progress(opts.ui, index, total_entries, written, size)?;
    }
    out.sync_data().map_err(|e| Error::io(e, &tmp_path))?;
    drop(out);
    if written != size {
        let _ = std::fs::remove_file(&tmp_path);
        return Err(Error::ArchiveFormat(format!("entry {name} truncated")));
    }
    std::fs::rename(&tmp_path, dst).map_err(|e| {
        let _ = std::fs::remove_file(&tmp_path);
        Error::io(e, dst)
    })?;
    if opts.preserve_mtime && opened.mtime_ms() > 0 {
        set_mtime(dst, opened.mtime_ms());
    }
    *budget -= written;
    report.extracted_files += 1;
    report.bytes_written += written;
    Ok(())
}

/// Thin wrapper around `by_index` / `by_index_decrypt` that reports skipped
/// encrypted entries and caches the password across entries.
#[allow(clippy::too_many_arguments)]
fn open_zip_entry<'a>(
    archive: &'a mut zip::ZipArchive<File>,
    name: &str,
    index: u64,
    _total_entries: u64,
    archive_path: &Path,
    opts: &mut ExtractOptions<'_>,
    report: &mut ExtractReport,
    password_cache: &mut Option<String>,
) -> Result<ZipEntryReader<'a>> {
    if password_cache.is_none() {
        *password_cache = opts.ui.password_for(archive_path);
    }
    let password: Option<Vec<u8>> = password_cache.as_ref().map(|p| p.as_bytes().to_vec());

    let result = match password {
        Some(ref pw) => archive.by_index_decrypt(index as usize, pw),
        None => archive.by_index(index as usize),
    };
    match result {
        Ok(file) => Ok(ZipEntryReader::new(file)),
        Err(zip::result::ZipError::UnsupportedArchive(m))
            if m.to_lowercase().contains("password") =>
        {
            if password.is_none() {
                report.skipped_encrypted += 1;
            }
            Err(Error::BadPassword(name.to_string()))
        }
        Err(e) if is_zip_invalid_password(&e) => {
            *password_cache = None;
            Err(Error::BadPassword(name.to_string()))
        }
        Err(e) => Err(e.into()),
    }
}

struct ZipEntryReader<'a> {
    reader: zip::read::ZipFile<'a, File>,
    size: u64,
    mtime: u64,
}

impl<'a> ZipEntryReader<'a> {
    fn new(file: zip::read::ZipFile<'a, File>) -> Self {
        let mtime = file
            .last_modified()
            .map(|dt| {
                let days = super::super::util::days_from_civil(
                    dt.year() as i32,
                    dt.month() as u32,
                    dt.day() as u32,
                );
                let secs = days * 86_400
                    + (dt.hour() as i64) * 3600
                    + (dt.minute() as i64) * 60
                    + dt.second() as i64;
                ((secs * 1000).max(0)) as u64
            })
            .unwrap_or(0);
        let size = file.size();
        ZipEntryReader {
            reader: file,
            size,
            mtime,
        }
    }

    fn size(&self) -> u64 {
        self.size
    }

    fn mtime_ms(&self) -> u64 {
        self.mtime
    }
}

impl Read for ZipEntryReader<'_> {
    fn read(&mut self, buf: &mut [u8]) -> std::io::Result<usize> {
        self.reader.read(buf)
    }
}

pub fn set_mtime(path: &Path, ms: u64) {
    let secs = (ms / 1000) as i64;
    let nanos = ((ms % 1000) * 1_000_000) as u32;
    if let Ok(f) = std::fs::OpenOptions::new().write(true).open(path) {
        let t = std::fs::FileTimes::new().set_modified(
            std::time::UNIX_EPOCH + std::time::Duration::new(secs.max(0) as u64, nanos),
        );
        let _ = f.set_times(t);
    }
}
