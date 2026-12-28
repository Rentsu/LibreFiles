//! 7z support via `sevenz-rust2` (pure Rust LZMA): listing, selective
//! extraction with password support (AES-256), and creation.
//!
//! Entry sizes are honoured as extraction limits and the shared `Limits`
//! guards apply. Encrypted archives are detected by the crate's
//! `MaybeBadPassword` error and routed through the password provider.

use super::{
    dest_path_for, report_progress, resolve_overwrite, ArchiveEntry, ExtractOptions, ExtractReport,
    OverwriteChoice,
};
use crate::cancel::CancelToken;
use crate::error::{Error, Result};
use crate::progress::ProgressSink;
use std::fs::File;
use std::io::{Read, Write};
use std::path::{Path, PathBuf};

fn to_password(pw: Option<&str>) -> sevenz_rust2::Password {
    match pw {
        Some(p) if !p.is_empty() => sevenz_rust2::Password::new(p),
        _ => sevenz_rust2::Password::empty(),
    }
}

fn entry_to_archive_entry(e: &sevenz_rust2::ArchiveEntry) -> ArchiveEntry {
    ArchiveEntry {
        name: e.name().to_string(),
        is_dir: e.is_directory(),
        size: e.size(),
        compressed_size: 0,
        mtime_ms: 0,
        encrypted: false,
        is_symlink: false,
    }
}

/// Hard errors vs. "password needed" (encrypted header or wrong password).
enum OpenErr {
    NeedPassword,
    Other(sevenz_rust2::Error),
}

fn needs_password(e: &sevenz_rust2::Error) -> bool {
    matches!(e, sevenz_rust2::Error::MaybeBadPassword(_))
}

type Meta = sevenz_rust2::Archive;
type Reader = sevenz_rust2::ArchiveReader<File>;

fn open_meta(path: &Path, password: Option<&str>) -> std::result::Result<Meta, OpenErr> {
    sevenz_rust2::Archive::open_with_password(path, &to_password(password)).map_err(|e| {
        if needs_password(&e) {
            OpenErr::NeedPassword
        } else {
            OpenErr::Other(e)
        }
    })
}

fn open_reader(path: &Path, password: Option<&str>) -> std::result::Result<Reader, OpenErr> {
    sevenz_rust2::ArchiveReader::open(path, to_password(password)).map_err(|e| {
        if needs_password(&e) {
            OpenErr::NeedPassword
        } else {
            OpenErr::Other(e)
        }
    })
}

pub fn list(path: &Path, passwords: &mut dyn super::PasswordProvider) -> Result<Vec<ArchiveEntry>> {
    let meta = match open_meta(path, None) {
        Ok(m) => m,
        Err(OpenErr::NeedPassword) => {
            let pw = passwords.password_for(path);
            match open_meta(path, pw.as_deref()) {
                Ok(m) => m,
                Err(_) => return Err(Error::BadPassword(path.display().to_string())),
            }
        }
        Err(OpenErr::Other(e)) => return Err(Error::from(e)),
    };
    Ok(meta.files.iter().map(entry_to_archive_entry).collect())
}

pub fn extract(path: &Path, mut opts: ExtractOptions<'_>) -> Result<ExtractReport> {
    if !opts.dest_dir.is_dir() {
        std::fs::create_dir_all(&opts.dest_dir).map_err(|e| Error::io(e, &opts.dest_dir))?;
    }
    let mut report = ExtractReport::default();
    let mut standing: Option<crate::conflicts::ConflictDecision> = None;
    let mut budget = opts.limits.max_total_bytes;
    let mut password: Option<String> = None;

    let mut reader = match open_reader(path, None) {
        Ok(r) => r,
        Err(OpenErr::NeedPassword) => {
            password = opts.ui.password_for(path);
            match open_reader(path, password.as_deref()) {
                Ok(r) => r,
                Err(_) => return Err(Error::BadPassword(path.display().to_string())),
            }
        }
        Err(OpenErr::Other(e)) => return Err(Error::from(e)),
    };

    let mut index = 0u64;
    let mut per_file_error: Option<Error> = None;
    let result = reader.for_each_entries(|e, data| {
        index += 1;
        if index > opts.limits.max_entries {
            per_file_error = Some(Error::ArchiveBomb("too many entries".into()));
            return Ok(false);
        }
        if let Err(e) = opts.cancel.check() {
            per_file_error = Some(e);
            return Ok(false);
        }
        let name = e.name().to_string();
        let is_dir = e.is_directory();
        let size = e.size();
        if let Some(only) = &opts.only {
            if !only.contains(&name) {
                return Ok(true);
            }
        }
        if size > opts.limits.max_entry_bytes {
            per_file_error = Some(Error::ArchiveBomb(format!("entry {name} too large")));
            return Ok(false);
        }
        let dst = match dest_path_for(&opts.dest_dir, &name) {
            Ok(d) => d,
            Err(err) => {
                per_file_error = Some(err);
                return Ok(false);
            }
        };
        if is_dir {
            if std::fs::create_dir_all(&dst).is_err() {
                per_file_error = Some(Error::Io(
                    std::io::Error::other("cannot create directory"),
                    dst,
                ));
                return Ok(false);
            }
            report.extracted_dirs += 1;
            return Ok(true);
        }
        if let Some(parent) = dst.parent() {
            let _ = std::fs::create_dir_all(parent);
        }
        let choice = match resolve_overwrite(&dst, opts.ui, &mut standing, Path::new(&name)) {
            Ok(c) => c,
            Err(err) => {
                per_file_error = Some(err);
                return Ok(false);
            }
        };
        let final_dst = match choice {
            OverwriteChoice::Skip => {
                report.skipped_existing += 1;
                return Ok(true);
            }
            OverwriteChoice::Unique => {
                crate::util::unique_name(dst.parent().unwrap_or_else(|| Path::new("/")), &dst)
            }
            OverwriteChoice::Replace => dst,
        };
        match stream_entry(
            data,
            &final_dst,
            size,
            index,
            &mut opts,
            &mut report,
            &mut budget,
        ) {
            Ok(()) => Ok(true),
            Err(err) => {
                per_file_error = Some(err);
                Ok(false)
            }
        }
    });
    match (result, per_file_error) {
        (Ok(()), None) => Ok(report),
        (Ok(()), Some(e)) => Err(e),
        // Encrypted streams opened with an empty password fail mid-read.
        (Err(ref e), _) if password.is_none() && needs_password(e) => {
            Err(Error::BadPassword(path.display().to_string()))
        }
        (Err(e), None) => Err(Error::from(e)),
        (Err(_), Some(e)) => Err(e),
    }
}

fn stream_entry(
    data: &mut dyn Read,
    dst: &Path,
    size: u64,
    index: u64,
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
    let mut buf = vec![0u8; crate::STREAM_BUF];
    let mut written: u64 = 0;
    loop {
        opts.cancel.check()?;
        let n = data
            .read(&mut buf)
            .map_err(|e| Error::ArchiveFormat(e.to_string()))?;
        if n == 0 {
            break;
        }
        written += n as u64;
        if written > size.max(1) && size > 0 || written > *budget {
            drop(out);
            let _ = std::fs::remove_file(&tmp_path);
            return Err(Error::ArchiveBomb(format!(
                "entry {} decompressed beyond declared size",
                dst.display()
            )));
        }
        out.write_all(&buf[..n])
            .map_err(|e| Error::io(e, &tmp_path))?;
        report_progress(opts.ui, index, 0, written, size)?;
    }
    out.sync_data().map_err(|e| Error::io(e, &tmp_path))?;
    drop(out);
    std::fs::rename(&tmp_path, dst).map_err(|e| {
        let _ = std::fs::remove_file(&tmp_path);
        Error::io(e, dst)
    })?;
    *budget -= written;
    report.extracted_files += 1;
    report.bytes_written += written;
    Ok(())
}

pub fn create(
    sources: &[PathBuf],
    dest: &Path,
    password: Option<&str>,
    cancel: &CancelToken,
    sink: &mut dyn ProgressSink,
) -> Result<crate::copymove::OpSummary> {
    let mut summary = crate::copymove::OpSummary::default();
    let mut writer = sevenz_rust2::ArchiveWriter::<File>::create(dest)
        .map_err(|e| Error::ArchiveFormat(e.to_string()))?;
    if let Some(pw_text) = password {
        if !pw_text.is_empty() {
            // AES-256 with the given password; the header is encrypted too.
            let aes =
                sevenz_rust2::encoder_options::AesEncoderOptions::new(to_password(Some(pw_text)));
            writer.set_content_methods(vec![sevenz_rust2::EncoderConfiguration::from(aes)]);
        }
    }
    let mut counter: u64 = 0;
    for src in sources {
        cancel.check()?;
        let meta = src.symlink_metadata().map_err(|e| Error::io(e, src))?;
        if meta.is_symlink() {
            continue;
        }
        let name = src
            .file_name()
            .map(|n| n.to_string_lossy().into_owned())
            .ok_or_else(|| Error::invalid("source has no file name"))?;
        if meta.is_dir() {
            // Recurse manually for bounded, honest progress reporting.
            summary.dirs_done +=
                push_dir_tree(&mut writer, src, &name, cancel, sink, &mut counter)?;
        } else {
            let f = File::open(src).map_err(|e| Error::io(e, src))?;
            let entry = sevenz_rust2::ArchiveEntry::from_path(src, name);
            writer
                .push_archive_entry(entry, Some(f))
                .map_err(|e| Error::ArchiveFormat(e.to_string()))?;
            summary.files_done += 1;
            summary.bytes_done += meta.len();
            counter += 1;
            sink.progress(&crate::progress::Stats {
                files_done: counter,
                files_total: sources.len() as u64,
                bytes_done: summary.bytes_done,
                bytes_total: 0,
            })?;
        }
    }
    writer
        .finish()
        .map_err(|e| Error::ArchiveFormat(e.to_string()))?;
    Ok(summary)
}

/// Recursively push a directory tree into the writer with per-file progress.
fn push_dir_tree(
    writer: &mut sevenz_rust2::ArchiveWriter<File>,
    dir: &Path,
    arc_name: &str,
    cancel: &CancelToken,
    sink: &mut dyn ProgressSink,
    counter: &mut u64,
) -> Result<u64> {
    let mut dirs = 1u64;
    let entry = sevenz_rust2::ArchiveEntry::new_directory(arc_name);
    writer
        .push_archive_entry::<std::io::Empty>(entry, None)
        .map_err(|e| Error::ArchiveFormat(e.to_string()))?;
    let rd = std::fs::read_dir(dir).map_err(|e| Error::io(e, dir))?;
    let mut children: Vec<(PathBuf, String)> = Vec::new();
    for e in rd {
        let e = e.map_err(|e| Error::io(e, dir))?;
        if e.file_type().map(|t| t.is_symlink()).unwrap_or(false) {
            continue;
        }
        let cname = e.file_name().to_string_lossy().into_owned();
        children.push((e.path(), format!("{arc_name}/{cname}")));
    }
    children.sort_by(|a, b| a.1.cmp(&b.1));
    for (path, name) in children {
        cancel.check()?;
        let meta = path.symlink_metadata().map_err(|e| Error::io(e, &path))?;
        if meta.is_dir() {
            dirs += push_dir_tree(writer, &path, &name, cancel, sink, counter)?;
        } else if meta.is_file() {
            let f = File::open(&path).map_err(|e| Error::io(e, &path))?;
            let entry = sevenz_rust2::ArchiveEntry::from_path(&path, name);
            writer
                .push_archive_entry(entry, Some(f))
                .map_err(|e| Error::ArchiveFormat(e.to_string()))?;
            *counter += 1;
            sink.progress(&crate::progress::Stats {
                files_done: *counter,
                files_total: 0,
                bytes_done: meta.len(),
                bytes_total: 0,
            })?;
        }
    }
    Ok(dirs)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::archive::testui::TestUi;
    use crate::archive::Limits;

    fn tmpdir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("lf_7z_{}_{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn sevenz_roundtrip() {
        let d = tmpdir("roundtrip");
        std::fs::create_dir_all(d.join("tree")).unwrap();
        let payload: Vec<u8> = (0..60_000u32).map(|i| (i % 7) as u8).collect();
        std::fs::write(d.join("tree/data.bin"), &payload).unwrap();
        std::fs::write(d.join("tree/notes.txt"), b"hello 7z").unwrap();
        let dest = d.join("out.7z");
        let cancel = CancelToken::new();
        let mut sink = crate::progress::NullSink;
        create(&[d.join("tree")], &dest, None, &cancel, &mut sink).unwrap();
        assert!(dest.metadata().unwrap().len() > 0);

        let entries = list(&dest, &mut super::super::NoPasswords).unwrap();
        assert!(entries.iter().any(|e| e.name.contains("notes.txt")));

        let out = d.join("out");
        std::fs::create_dir_all(&out).unwrap();
        let mut ui = TestUi::new(crate::conflicts::ConflictDecision::Replace);
        let report = extract(
            &dest,
            ExtractOptions {
                dest_dir: out.clone(),
                only: None,
                limits: Limits::default(),
                preserve_mtime: false,
                cancel: &cancel,
                ui: &mut ui,
            },
        )
        .unwrap();
        assert_eq!(report.extracted_files, 2);
        assert_eq!(
            std::fs::read(out.join("tree/notes.txt")).unwrap(),
            b"hello 7z"
        );
        assert_eq!(std::fs::read(out.join("tree/data.bin")).unwrap(), payload);
        std::fs::remove_dir_all(&d).unwrap();
    }
}
