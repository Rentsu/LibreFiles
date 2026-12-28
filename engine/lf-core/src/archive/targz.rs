//! TAR, TAR.GZ and single-file GZIP handling via the `tar` + `flate2` crates.

use super::{
    dest_path_for, report_progress, resolve_overwrite, ArchiveEntry, ExtractOptions, ExtractReport,
    OverwriteChoice,
};
use crate::cancel::CancelToken;
use crate::error::{Error, Result};
use crate::progress::{ProgressSink, Stats};
use crate::STREAM_BUF;
use std::fs::File;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};

// ---------------- listing ----------------

pub fn list_tar(path: &Path) -> Result<Vec<ArchiveEntry>> {
    let f = File::open(path).map_err(|e| Error::io(e, path))?;
    let mut ar = tar::Archive::new(f);
    let mut out = Vec::new();
    for e in ar
        .entries()
        .map_err(|e| Error::ArchiveFormat(e.to_string()))?
    {
        let e = e.map_err(|e| Error::ArchiveFormat(e.to_string()))?;
        let size = e.header().size().unwrap_or(0);
        out.push(ArchiveEntry {
            name: e
                .header()
                .path()
                .map(|p| p.to_string_lossy().into_owned())
                .unwrap_or_default(),
            is_dir: e.header().entry_type().is_dir(),
            size,
            compressed_size: 0,
            mtime_ms: e
                .header()
                .mtime()
                .map(|s| s.saturating_mul(1000))
                .unwrap_or(0),
            encrypted: false,
            is_symlink: e.header().entry_type().is_symlink(),
        });
    }
    Ok(out)
}

pub fn list_tar_gz(path: &Path) -> Result<Vec<ArchiveEntry>> {
    let f = File::open(path).map_err(|e| Error::io(e, path))?;
    let gz = flate2::read::GzDecoder::new(f);
    let mut ar = tar::Archive::new(gz);
    let mut out = Vec::new();
    for e in ar
        .entries()
        .map_err(|e| Error::ArchiveFormat(e.to_string()))?
    {
        let e = e.map_err(|e| Error::ArchiveFormat(e.to_string()))?;
        let size = e.header().size().unwrap_or(0);
        out.push(ArchiveEntry {
            name: e
                .header()
                .path()
                .map(|p| p.to_string_lossy().into_owned())
                .unwrap_or_default(),
            is_dir: e.header().entry_type().is_dir(),
            size,
            compressed_size: 0,
            mtime_ms: e
                .header()
                .mtime()
                .map(|s| s.saturating_mul(1000))
                .unwrap_or(0),
            encrypted: false,
            is_symlink: e.header().entry_type().is_symlink(),
        });
    }
    Ok(out)
}

// ---------------- extraction ----------------

fn extract_stream<R: Read>(
    reader: R,
    compressed_size_hint: u64,
    opts: &mut ExtractOptions<'_>,
) -> Result<ExtractReport> {
    if !opts.dest_dir.is_dir() {
        std::fs::create_dir_all(&opts.dest_dir).map_err(|e| Error::io(e, &opts.dest_dir))?;
    }
    let mut report = ExtractReport::default();
    let mut standing: Option<crate::conflicts::ConflictDecision> = None;
    let mut budget = opts.limits.max_total_bytes;
    let mut ar = tar::Archive::new(reader);
    ar.set_preserve_permissions(true);

    let entries = ar
        .entries()
        .map_err(|e| Error::ArchiveFormat(e.to_string()))?;
    let mut index = 0u64;
    for e in entries {
        opts.cancel.check()?;
        index += 1;
        if index > opts.limits.max_entries {
            return Err(Error::ArchiveBomb("too many entries".into()));
        }
        let e = e.map_err(|e| Error::ArchiveFormat(e.to_string()))?;
        let header = e.header();
        // Safety: never extract symlinks/hardlinks (path-escape vector).
        if header.entry_type().is_symlink() || header.entry_type() == tar::EntryType::Link {
            continue;
        }
        let name = header
            .path()
            .map_err(|e| Error::ArchiveFormat(e.to_string()))?
            .to_string_lossy()
            .into_owned();
        if name.is_empty() {
            continue;
        }
        let size = header
            .size()
            .map_err(|e| Error::ArchiveFormat(e.to_string()))?;
        if size > opts.limits.max_entry_bytes {
            return Err(Error::ArchiveBomb(format!("entry {name} too large")));
        }
        let entry_type = header.entry_type();
        let dst = dest_path_for(&opts.dest_dir, &name)?;
        if entry_type.is_dir() {
            std::fs::create_dir_all(&dst).map_err(|e| Error::io(e, &dst))?;
            report.extracted_dirs += 1;
            continue;
        }
        if let Some(parent) = dst.parent() {
            std::fs::create_dir_all(parent).map_err(|e| Error::io(e, parent))?;
        }
        match resolve_overwrite(&dst, opts.ui, &mut standing, Path::new(&name))? {
            OverwriteChoice::Skip => {
                report.skipped_existing += 1;
                continue;
            }
            OverwriteChoice::Unique => {
                let alt =
                    crate::util::unique_name(dst.parent().unwrap_or_else(|| Path::new("/")), &dst);
                stream_entry_to(
                    e,
                    &alt,
                    size,
                    index,
                    compressed_size_hint,
                    opts,
                    &mut report,
                    &mut budget,
                )?;
            }
            OverwriteChoice::Replace => {
                stream_entry_to(
                    e,
                    &dst,
                    size,
                    index,
                    compressed_size_hint,
                    opts,
                    &mut report,
                    &mut budget,
                )?;
            }
        }
    }
    Ok(report)
}

#[allow(clippy::too_many_arguments)]
fn stream_entry_to<R: Read>(
    mut e: tar::Entry<'_, R>,
    dst: &Path,
    size: u64,
    index: u64,
    compressed_hint: u64,
    opts: &mut ExtractOptions<'_>,
    report: &mut ExtractReport,
    budget: &mut u64,
) -> Result<()> {
    if size > *budget {
        return Err(Error::ArchiveBomb(format!(
            "extraction budget exhausted at entry {}",
            dst.display()
        )));
    }
    let tmp_path = dst.with_file_name(format!(
        ".{}.lfext",
        dst.file_name().unwrap_or_default().to_string_lossy()
    ));
    let mut out = File::create(&tmp_path).map_err(|e| Error::io(e, &tmp_path))?;
    let mut buf = vec![0u8; STREAM_BUF];
    let mut written: u64 = 0;
    loop {
        opts.cancel.check()?;
        let n = e
            .read(&mut buf)
            .map_err(|err| Error::ArchiveFormat(err.to_string()))?;
        if n == 0 {
            break;
        }
        written += n as u64;
        if written > size || written > *budget {
            drop(out);
            let _ = std::fs::remove_file(&tmp_path);
            return Err(Error::ArchiveBomb(format!(
                "entry {} decompressed beyond declared size",
                dst.display()
            )));
        }
        out.write_all(&buf[..n])
            .map_err(|er| Error::io(er, &tmp_path))?;
        report_progress(opts.ui, index, 0, written, compressed_hint)?;
    }
    out.sync_data().map_err(|er| Error::io(er, &tmp_path))?;
    drop(out);
    if written != size {
        let _ = std::fs::remove_file(&tmp_path);
        return Err(Error::ArchiveFormat(format!(
            "entry {} truncated",
            dst.display()
        )));
    }
    std::fs::rename(&tmp_path, dst).map_err(|er| {
        let _ = std::fs::remove_file(&tmp_path);
        Error::io(er, dst)
    })?;
    if opts.preserve_mtime {
        if let Ok(m) = e.header().mtime() {
            super::zipread::set_mtime(dst, m.saturating_mul(1000));
        }
    }
    *budget -= written;
    report.extracted_files += 1;
    report.bytes_written += written;
    Ok(())
}

pub fn extract_tar(path: &Path, mut opts: ExtractOptions<'_>) -> Result<ExtractReport> {
    let f = File::open(path).map_err(|e| Error::io(e, path))?;
    let meta = f.metadata().map_err(|e| Error::io(e, path))?;
    extract_stream(f, meta.len(), &mut opts)
}

pub fn extract_tar_gz(path: &Path, mut opts: ExtractOptions<'_>) -> Result<ExtractReport> {
    let f = File::open(path).map_err(|e| Error::io(e, path))?;
    let meta = f.metadata().map_err(|e| Error::io(e, path))?;
    extract_stream(flate2::read::GzDecoder::new(f), meta.len(), &mut opts)
}

/// Extract a single .gz (not tar): gunzip into dest_dir/<inner-name>.
pub fn extract_gz(path: &Path, mut opts: ExtractOptions<'_>) -> Result<ExtractReport> {
    let mut report = ExtractReport::default();
    if !opts.dest_dir.is_dir() {
        std::fs::create_dir_all(&opts.dest_dir).map_err(|e| Error::io(e, &opts.dest_dir))?;
    }
    opts.cancel.check()?;
    let f = File::open(path).map_err(|e| Error::io(e, path))?;
    let mut dec = flate2::read::GzDecoder::new(f);
    // Inner name from gzip header, falling back to the file name.
    let inner = dec
        .header()
        .and_then(|h| {
            h.filename()
                .map(|n| String::from_utf8_lossy(n).into_owned())
        })
        .unwrap_or_else(|| {
            path.file_name()
                .map(|n| n.to_string_lossy().trim_end_matches(".gz").to_string())
                .unwrap_or_else(|| "decompressed.bin".to_string())
        });
    let dst = dest_path_for(&opts.dest_dir, &inner)?;
    if dst.symlink_metadata().is_ok() {
        let mut standing = None;
        match resolve_overwrite(&dst, opts.ui, &mut standing, path)? {
            OverwriteChoice::Skip => {
                report.skipped_existing += 1;
                return Ok(report);
            }
            OverwriteChoice::Unique => {
                let alt =
                    crate::util::unique_name(dst.parent().unwrap_or_else(|| Path::new("/")), &dst);
                let _ = alt;
                return gunzip_to(&mut dec, &dst, &mut opts, &mut report).map(|_| report.clone());
            }
            OverwriteChoice::Replace => {
                return gunzip_to(&mut dec, &dst, &mut opts, &mut report).map(|_| report.clone())
            }
        }
    }
    gunzip_to(&mut dec, &dst, &mut opts, &mut report)?;
    Ok(report)
}

fn gunzip_to(
    dec: &mut flate2::read::GzDecoder<File>,
    dst: &Path,
    opts: &mut ExtractOptions<'_>,
    report: &mut ExtractReport,
) -> Result<()> {
    let tmp_path = dst.with_file_name(format!(
        ".{}.lfext",
        dst.file_name().unwrap_or_default().to_string_lossy()
    ));
    let mut out = File::create(&tmp_path).map_err(|e| Error::io(e, &tmp_path))?;
    let mut buf = vec![0u8; STREAM_BUF];
    let mut written: u64 = 0;
    loop {
        opts.cancel.check()?;
        let n = dec.read(&mut buf).map_err(|e| Error::io(e, dst))?;
        if n == 0 {
            break;
        }
        written += n as u64;
        if written > opts.limits.max_total_bytes {
            let _ = std::fs::remove_file(&tmp_path);
            return Err(Error::ArchiveBomb("gunzip budget exhausted".into()));
        }
        out.write_all(&buf[..n])
            .map_err(|e| Error::io(e, &tmp_path))?;
        report_progress(opts.ui, 1, 1, written, 0)?;
    }
    out.sync_data().map_err(|e| Error::io(e, &tmp_path))?;
    drop(out);
    std::fs::rename(&tmp_path, dst).map_err(|e| {
        let _ = std::fs::remove_file(&tmp_path);
        Error::io(e, dst)
    })?;
    report.extracted_files += 1;
    report.bytes_written += written;
    Ok(())
}

// ---------------- creation ----------------

fn append_tar_sources<W: Write + Send>(
    builder: &mut tar::Builder<W>,
    sources: &[PathBuf],
    cancel: &CancelToken,
    sink: &mut dyn ProgressSink,
) -> Result<crate::copymove::OpSummary> {
    let mut summary = crate::copymove::OpSummary::default();
    let mut stack: Vec<PathBuf> = sources.to_vec();
    while let Some(p) = stack.pop() {
        cancel.check()?;
        let meta = p.symlink_metadata().map_err(|e| Error::io(e, &p))?;
        if meta.is_symlink() {
            continue;
        }
        if meta.is_dir() {
            builder
                .append_dir_all(file_name_str(&p), &p)
                .map_err(|e| Error::ArchiveFormat(e.to_string()))?;
            summary.dirs_done += 1;
            continue;
        }
        if !meta.is_file() {
            continue;
        }
        let mut f = File::open(&p).map_err(|e| Error::io(e, &p))?;
        let mut header = tar::Header::new_gnu();
        header.set_size(meta.len());
        header.set_mode(0o644);
        header.set_cksum();
        builder
            .append_data(&mut header, file_name_str(&p), &mut f)
            .map_err(|e| Error::ArchiveFormat(e.to_string()))?;
        summary.files_done += 1;
        summary.bytes_done += meta.len();
        sink.progress(&Stats {
            files_done: summary.files_done,
            files_total: 0,
            bytes_done: summary.bytes_done,
            bytes_total: 0,
        })?;
    }
    Ok(summary)
}

fn file_name_str(p: &Path) -> String {
    p.file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_else(|| "entry".to_string())
}

pub fn create_tar(
    sources: &[PathBuf],
    dest: &Path,
    cancel: &CancelToken,
    sink: &mut dyn ProgressSink,
) -> Result<crate::copymove::OpSummary> {
    let f = File::create(dest).map_err(|e| Error::io(e, dest))?;
    let mut builder = tar::Builder::new(f);
    builder.mode(tar::HeaderMode::Deterministic);
    let summary = append_tar_sources(&mut builder, sources, cancel, sink)?;
    builder
        .finish()
        .map_err(|e| Error::ArchiveFormat(e.to_string()))?;
    Ok(summary)
}

pub fn create_tar_gz(
    sources: &[PathBuf],
    dest: &Path,
    _deflate_level: u8,
    cancel: &CancelToken,
    sink: &mut dyn ProgressSink,
) -> Result<crate::copymove::OpSummary> {
    let f = File::create(dest).map_err(|e| Error::io(e, dest))?;
    let enc = flate2::write::GzEncoder::new(f, flate2::Compression::default());
    let mut builder = tar::Builder::new(enc);
    builder.mode(tar::HeaderMode::Deterministic);
    let summary = append_tar_sources(&mut builder, sources, cancel, sink)?;
    let enc = builder
        .into_inner()
        .map_err(|e| Error::ArchiveFormat(e.to_string()))?;
    enc.finish().map_err(|e| Error::io(e, dest))?;
    Ok(summary)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::archive::testui::TestUi;
    use crate::archive::Limits;
    use crate::progress::NullSink;

    fn tmpdir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("lf_targz_{}_{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    fn extract_opts<'a>(
        dest: &Path,
        cancel: &'a CancelToken,
        ui: &'a mut TestUi,
    ) -> ExtractOptions<'a> {
        ExtractOptions {
            dest_dir: dest.to_path_buf(),
            only: None,
            limits: Limits::default(),
            preserve_mtime: true,
            cancel,
            ui,
        }
    }

    #[test]
    fn tar_gz_roundtrip() {
        let d = tmpdir("roundtrip");
        std::fs::create_dir_all(d.join("tree/nested")).unwrap();
        std::fs::write(d.join("tree/a.txt"), b"alpha").unwrap();
        std::fs::write(d.join("tree/nested/b.bin"), vec![5u8; 50_000]).unwrap();
        let dest = d.join("out.tar.gz");
        let cancel = CancelToken::new();
        let mut sink = NullSink;
        create_tar_gz(&[d.join("tree")], &dest, 6, &cancel, &mut sink).unwrap();

        let entries = list_tar_gz(&dest).unwrap();
        assert!(entries.iter().any(|e| e.name.ends_with("a.txt")));
        assert!(entries.iter().any(|e| e.name.ends_with("b.bin")));

        let out = d.join("out");
        std::fs::create_dir_all(&out).unwrap();
        let mut ui = TestUi::new(crate::conflicts::ConflictDecision::Replace);
        let report = extract_tar_gz(&dest, extract_opts(&out, &cancel, &mut ui)).unwrap();
        assert_eq!(report.extracted_files, 2);
        assert_eq!(std::fs::read(out.join("tree/a.txt")).unwrap(), b"alpha");
        assert_eq!(
            std::fs::read(out.join("tree/nested/b.bin")).unwrap().len(),
            50_000
        );
        std::fs::remove_dir_all(&d).unwrap();
    }

    #[test]
    fn tar_rejects_symlink_extraction() {
        let d = tmpdir("symlink");
        let inner = d.join("payload");
        std::fs::create_dir_all(&inner).unwrap();
        std::fs::write(inner.join("f.txt"), b"x").unwrap();
        // Create a tar containing a symlink entry via tar crate directly.
        let tar_path = d.join("link.tar");
        let f = File::create(&tar_path).unwrap();
        let mut builder = tar::Builder::new(f);
        let mut h = tar::Header::new_gnu();
        h.set_entry_type(tar::EntryType::Symlink);
        h.set_size(0);
        h.set_cksum();
        builder
            .append_data(&mut h, "escape", std::io::empty())
            .unwrap();
        builder.finish().unwrap();
        let out = d.join("out");
        std::fs::create_dir_all(&out).unwrap();
        let cancel = CancelToken::new();
        let mut ui = TestUi::new(crate::conflicts::ConflictDecision::Replace);
        let report = extract_tar(&tar_path, extract_opts(&out, &cancel, &mut ui)).unwrap();
        assert_eq!(report.extracted_files, 0);
        assert!(!out.join("escape").exists());
        std::fs::remove_dir_all(&d).unwrap();
    }

    #[test]
    fn gz_single_file_roundtrip() {
        let d = tmpdir("gz");
        std::fs::write(d.join("data.bin"), vec![3u8; 100_000]).unwrap();
        let gz_path = d.join("data.bin.gz");
        {
            let mut src = File::open(d.join("data.bin")).unwrap();
            let mut w = File::create(&gz_path).unwrap();
            let mut enc = flate2::write::GzEncoder::new(&mut w, flate2::Compression::default());
            std::io::copy(&mut src, &mut enc).unwrap();
            enc.finish().unwrap();
        }
        let out = d.join("out");
        std::fs::create_dir_all(&out).unwrap();
        let cancel = CancelToken::new();
        let mut ui = TestUi::new(crate::conflicts::ConflictDecision::Replace);
        let report = extract_gz(&gz_path, extract_opts(&out, &cancel, &mut ui)).unwrap();
        assert_eq!(report.extracted_files, 1);
        assert_eq!(std::fs::read(out.join("data.bin")).unwrap().len(), 100_000);
        std::fs::remove_dir_all(&d).unwrap();
    }
}
