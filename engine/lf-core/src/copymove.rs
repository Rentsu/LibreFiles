//! Core file operations: copy, move, delete, rename, mkdir.
//!
//! Data-integrity rules enforced here:
//! * Writes go to a temporary file, are fsynced, then atomically renamed.
//! * Copies are verified by re-reading the destination and comparing a
//!   streaming CRC32 (and always the size) **before** a move deletes its
//!   source.
//! * Symlinks are never followed during recursive copy/delete.
//! * Every loop honours the CancelToken.

use crate::cancel::CancelToken;
use crate::conflicts::{apply_to_all, ConflictDecision, ConflictResolver};
use crate::error::{Error, Result};
use crate::progress::{ProgressSink, Stats};
use crate::STREAM_BUF;
use std::fs::{File, OpenOptions};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};

/// Outcome summary returned to the caller after a batch operation.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct OpSummary {
    pub files_done: u64,
    pub files_skipped: u64,
    pub dirs_done: u64,
    pub bytes_done: u64,
}

/// Combined operation UI: progress + conflict decisions from one borrow.
/// The JNI layer implements this with a single JNIEnv; tests use simple stubs.
pub trait OpUi: ProgressSink + ConflictResolver {}

/// Blanket: anything that is both a sink and a resolver is an OpUi.
impl<T: ProgressSink + ConflictResolver> OpUi for T {}

/// Compose two implementations into one OpUi (used by tests and library users).
pub struct Composed<S: ProgressSink, R: ConflictResolver> {
    pub sink: S,
    pub resolver: R,
}

impl<S: ProgressSink, R: ConflictResolver> ProgressSink for Composed<S, R> {
    fn progress(&mut self, stats: &Stats) -> Result<()> {
        self.sink.progress(stats)
    }
}

impl<S: ProgressSink, R: ConflictResolver> ConflictResolver for Composed<S, R> {
    fn resolve(&mut self, src: &Path, dst: &Path) -> ConflictDecision {
        self.resolver.resolve(src, dst)
    }
}

pub struct CopyOptions<'a> {
    pub move_op: bool,
    pub verify: bool,
    pub cancel: &'a CancelToken,
    pub ui: &'a mut dyn OpUi,
}

fn stat_path(p: &Path) -> Result<std::fs::Metadata> {
    p.symlink_metadata().map_err(|e| {
        if e.kind() == std::io::ErrorKind::NotFound {
            Error::NotFound(p.to_path_buf())
        } else {
            Error::io(e, p)
        }
    })
}

/// Reject recursive transfers before creating any destination directories.
pub fn copy_into(
    sources: &[PathBuf],
    dest_dir: &Path,
    opts: &mut CopyOptions<'_>,
) -> Result<OpSummary> {
    if !dest_dir.is_dir() {
        return Err(Error::NotFound(dest_dir.to_path_buf()));
    }
    let dest = dest_dir.canonicalize().map_err(|e| Error::io(e, dest_dir))?;
    let mut targets = Vec::with_capacity(sources.len());
    for src in sources {
        opts.cancel.check()?;
        let meta = stat_path(src)?;
        let name = src
            .file_name()
            .ok_or_else(|| Error::invalid("source has no file name"))?;
        let target = dest.join(name);
        if meta.is_dir() {
            let source = src.canonicalize().map_err(|e| Error::io(e, src))?;
            if dest.starts_with(&source) || target == source {
                return Err(Error::invalid("cannot transfer a folder into itself"));
            }
        }
        targets.push(target);
    }

    let mut standing = None;
    let mut summary = OpSummary::default();
    for (src, target) in sources.iter().zip(&targets) {
        opts.cancel.check()?;
        let done = transfer_one(src, target, &mut standing, opts)?;
        summary.files_done += done.files_done;
        summary.files_skipped += done.files_skipped;
        summary.dirs_done += done.dirs_done;
        summary.bytes_done += done.bytes_done;
    }
    Ok(summary)
}

/// Resolve a conflict once. Choosing a name must never write or remove a file.
fn choose_target(
    src: &Path,
    target: &Path,
    standing: &mut Option<ConflictDecision>,
    opts: &mut CopyOptions<'_>,
) -> Result<Option<PathBuf>> {
    let decision = match *standing {
        Some(d) => d,
        None => {
            let d = opts.ui.resolve(src, target);
            *standing = apply_to_all(d);
            (*standing).unwrap_or(d)
        }
    };
    match decision {
        ConflictDecision::Skip | ConflictDecision::SkipAll => Ok(None),
        ConflictDecision::Cancel => Err(Error::Cancelled),
        ConflictDecision::KeepBoth | ConflictDecision::KeepBothAll => {
            let dir = target
                .parent()
                .ok_or_else(|| Error::invalid("missing parent"))?;
            let alt = crate::util::unique_name(dir, target);
            if alt.try_exists().map_err(|e| Error::io(e, &alt))? || alt.is_symlink() {
                return Err(Error::Exists(alt));
            }
            Ok(Some(alt))
        }
        ConflictDecision::Replace | ConflictDecision::ReplaceAll => {
            let same_file = !src.is_symlink()
                && src.canonicalize().map_err(|e| Error::io(e, src))? == target;
            if src == target || same_file {
                return Err(Error::invalid("source and destination are the same file"));
            }
            Ok(Some(target.to_path_buf()))
        }
    }
}

fn transfer_one(
    src: &Path,
    target: &Path,
    standing: &mut Option<ConflictDecision>,
    opts: &mut CopyOptions<'_>,
) -> Result<OpSummary> {
    opts.cancel.check()?;
    let mut summary = OpSummary::default();
    let meta = stat_path(src)?;
    let existing = match target.symlink_metadata() {
        Ok(m) => Some(m),
        Err(e) if e.kind() == std::io::ErrorKind::NotFound => None,
        Err(e) => return Err(Error::io(e, target)),
    };
    if existing.as_ref().is_some_and(|m| m.is_symlink()) {
        return Err(Error::UnsafePath(target.display().to_string()));
    }
    if meta.is_dir() {
        match existing {
            Some(m) if !m.is_dir() => return Err(Error::Exists(target.to_path_buf())),
            Some(_) => {
                if src.canonicalize().map_err(|e| Error::io(e, src))? == target {
                    return Err(Error::invalid("cannot transfer a folder into itself"));
                }
            }
            None => std::fs::create_dir(target).map_err(|e| Error::io(e, target))?,
        }
        summary.dirs_done += 1;
        for entry in std::fs::read_dir(src).map_err(|e| Error::io(e, src))? {
            let child = entry.map_err(|e| Error::io(e, src))?;
            let dest = target.join(child.file_name());
            let s = transfer_one(&child.path(), &dest, standing, opts)?;
            summary.files_done += s.files_done;
            summary.files_skipped += s.files_skipped;
            summary.dirs_done += s.dirs_done;
            summary.bytes_done += s.bytes_done;
        }
        if opts.move_op && summary.files_skipped == 0 {
            std::fs::remove_dir(src).map_err(|e| Error::io(e, src))?;
        }
        return Ok(summary);
    }

    if existing.as_ref().is_some_and(|m| !m.is_file()) {
        return Err(Error::Exists(target.to_path_buf()));
    }
    let dest = if existing.is_some() {
        let Some(selected) = choose_target(src, target, standing, opts)? else {
            summary.files_skipped = 1;
            return Ok(summary);
        };
        selected
    } else {
        target.to_path_buf()
    };
    opts.cancel.check()?;
    if meta.is_symlink() {
        if dest == target && existing.is_some() {
            return Err(Error::Exists(dest));
        }
        let data = std::fs::read_link(src).map_err(|e| Error::io(e, src))?;
        #[cfg(unix)]
        std::os::unix::fs::symlink(&data, &dest).map_err(|e| Error::io(e, &dest))?;
        #[cfg(not(unix))]
        return Err(Error::invalid("symlink creation unsupported"));
    } else if !meta.is_file() {
        return Err(Error::invalid("not a regular file"));
    } else if opts.move_op && !opts.verify && same_device(src, &dest)? {
        if (existing.is_none() || dest != target) && dest.symlink_metadata().is_ok() {
            return Err(Error::Exists(dest));
        }
        std::fs::rename(src, &dest).map_err(|e| Error::io(e, &dest))?;
        summary.files_done = 1;
        summary.bytes_done = meta.len();
        return Ok(summary);
    } else {
        let replace = existing.is_some() && dest == target;
        let tmp = copy_to_temp(src, &dest, meta.len(), opts.cancel, opts.ui, opts.verify)?;
        if !replace && dest.symlink_metadata().is_ok() {
            return Err(Error::Exists(dest));
        }
        tmp.commit(&dest)?;
        preserve_mtime(src, &dest);
        summary.bytes_done = meta.len();
    }
    if opts.move_op {
        std::fs::remove_file(src).map_err(|e| Error::io(e, src))?;
    }
    summary.files_done = 1;
    Ok(summary)
}

fn same_device(a: &Path, b: &Path) -> Result<bool> {
    #[cfg(unix)]
    {
        use std::os::unix::fs::MetadataExt;
        let ma = a.metadata().map_err(|e| Error::io(e, a))?;
        let mb_parent = b.parent().unwrap_or_else(|| Path::new("/"));
        let mb = mb_parent.metadata().map_err(|e| Error::io(e, mb_parent))?;
        Ok(ma.dev() == mb.dev())
    }
    #[cfg(not(unix))]
    {
        Ok(false)
    }
}

/// Streaming copy with fsync + (optional) verification read of the target.
/// Writes to `<target>.lftmp` in the same directory, then renames atomically.
pub fn copy_file_verified(
    src: &Path,
    target: &Path,
    size: u64,
    cancel: &CancelToken,
    sink: &mut dyn ProgressSink,
    verify: bool,
) -> Result<()> {
    let temp = copy_to_temp(src, target, size, cancel, sink, verify)?;
    temp.commit(target)?;
    preserve_mtime(src, target);
    Ok(())
}

struct PendingCopy(Option<PathBuf>);

impl PendingCopy {
    fn commit(mut self, target: &Path) -> Result<()> {
        let path = self.0.as_ref().expect("pending copy must have a path");
        std::fs::rename(path, target).map_err(|e| Error::io(e, target))?;
        self.0 = None;
        Ok(())
    }
}

impl Drop for PendingCopy {
    fn drop(&mut self) {
        if let Some(path) = &self.0 {
            let _ = std::fs::remove_file(path);
        }
    }
}

fn copy_to_temp(
    src: &Path,
    target: &Path,
    size: u64,
    cancel: &CancelToken,
    sink: &mut dyn ProgressSink,
    verify: bool,
) -> Result<PendingCopy> {
    let target_dir = target
        .parent()
        .ok_or_else(|| Error::invalid("target has no parent"))?;
    let tmp_name = format!(
        ".{}.lftmp",
        target.file_name().unwrap_or_default().to_string_lossy()
    );
    let tmp = target_dir.join(tmp_name);

    let pending;
    let mut src_crc = crc32::Crc32::new();
    let mut copied: u64 = 0;
    {
        let mut reader = File::open(src).map_err(|e| Error::io(e, src))?;
        let mut writer = BufWriterSync::create(&tmp)?;
        pending = PendingCopy(Some(tmp.clone()));
        let mut buf = vec![0u8; STREAM_BUF];
        loop {
            cancel.check()?;
            let n = reader.read(&mut buf).map_err(|e| Error::io(e, src))?;
            if n == 0 {
                break;
            }
            src_crc.update(&buf[..n]);
            writer.write_all(&buf[..n])?;
            copied += n as u64;
            sink.progress(&Stats {
                files_done: 0,
                files_total: 1,
                bytes_done: copied,
                bytes_total: size,
            })?;
        }
        writer.finish()?; // flush + fsync
    }
    if copied != size {
        return Err(Error::io(
            std::io::Error::new(
                std::io::ErrorKind::UnexpectedEof,
                "source shrank during copy",
            ),
            src,
        ));
    }
    if verify {
        let mut dst_crc = crc32::Crc32::new();
        let mut verifier = File::open(&tmp).map_err(|e| Error::io(e, &tmp))?;
        let mut buf = vec![0u8; STREAM_BUF];
        let mut verified_len = 0u64;
        loop {
            cancel.check()?;
            let n = verifier.read(&mut buf).map_err(|e| Error::io(e, &tmp))?;
            if n == 0 {
                break;
            }
            dst_crc.update(&buf[..n]);
            verified_len += n as u64;
        }
        if verified_len != size || dst_crc.value() != src_crc.value() {
            return Err(Error::io(
                std::io::Error::other("destination verification failed"),
                target,
            ));
        }
    }
    cancel.check()?;
    Ok(pending)
}

fn preserve_mtime(src: &Path, dst: &Path) {
    let Ok(meta) = src.metadata() else { return };
    let Ok(modified) = meta.modified() else {
        return;
    };
    let Ok(file) = File::open(dst) else { return };
    let accessed = meta.accessed().unwrap_or(std::time::UNIX_EPOCH);
    let times = std::fs::FileTimes::new()
        .set_accessed(accessed)
        .set_modified(modified);
    let _ = file.set_times(times);
}

/// Buffered writer that fsyncs on finish.
struct BufWriterSync {
    file: File,
    path: PathBuf,
    buf: Vec<u8>,
    pos: usize,
}

impl BufWriterSync {
    fn create(path: &Path) -> Result<Self> {
        let file = OpenOptions::new()
            .write(true)
            .create_new(true)
            .open(path)
            .map_err(|e| Error::io(e, path))?;
        Ok(BufWriterSync {
            file,
            path: path.to_path_buf(),
            buf: vec![0u8; STREAM_BUF],
            pos: 0,
        })
    }

    fn write_all(&mut self, data: &[u8]) -> Result<()> {
        let mut rest = data;
        while !rest.is_empty() {
            if self.pos == self.buf.len() {
                self.flush_buf()?;
            }
            let n = rest.len().min(self.buf.len() - self.pos);
            self.buf[self.pos..self.pos + n].copy_from_slice(&rest[..n]);
            self.pos += n;
            rest = &rest[n..];
        }
        Ok(())
    }

    fn flush_buf(&mut self) -> Result<()> {
        if self.pos > 0 {
            self.file
                .write_all(&self.buf[..self.pos])
                .map_err(|e| Error::io(e, &self.path))?;
            self.pos = 0;
        }
        Ok(())
    }

    fn finish(mut self) -> Result<()> {
        self.flush_buf()?;
        self.file
            .sync_data()
            .map_err(|e| Error::io(e, &self.path))?;
        Ok(())
    }
}

/// Minimal CRC32 (IEEE 802.3, reflected) with a 256-entry table. Used for copy
/// verification and ZIP; test vectors below pin the implementation.
pub mod crc32 {
    static mut TABLE: [u32; 256] = [0; 256];
    static INIT: std::sync::Once = std::sync::Once::new();

    fn init_table() {
        INIT.call_once(|| unsafe {
            for i in 0..256u32 {
                let mut c = i;
                for _ in 0..8 {
                    c = if c & 1 != 0 {
                        0xEDB88320 ^ (c >> 1)
                    } else {
                        c >> 1
                    };
                }
                TABLE[i as usize] = c;
            }
        });
    }

    #[derive(Clone)]
    pub struct Crc32 {
        state: u32,
    }

    impl Crc32 {
        pub fn new() -> Self {
            init_table();
            Crc32 { state: 0xFFFF_FFFF }
        }

        pub fn update(&mut self, data: &[u8]) {
            let mut s = self.state;
            for &b in data {
                unsafe {
                    let idx = ((s ^ b as u32) & 0xFF) as usize;
                    s = TABLE[idx] ^ (s >> 8);
                }
            }
            self.state = s;
        }

        pub fn value(&self) -> u32 {
            !self.state
        }
    }

    impl Default for Crc32 {
        fn default() -> Self {
            Self::new()
        }
    }

    #[cfg(test)]
    mod tests {
        use super::*;

        #[test]
        fn known_vectors() {
            let mut c = Crc32::new();
            c.update(b"123456789");
            assert_eq!(c.value(), 0xCBF4_3926);
            let mut c = Crc32::new();
            c.update(b"");
            assert_eq!(c.value(), 0x0000_0000);
            let mut c = Crc32::new();
            c.update(b"The quick brown fox jumps over the lazy dog");
            assert_eq!(c.value(), 0x414F_A339);
        }
    }
}

/// Delete files/directories recursively. Symlinks are removed, not followed.
pub fn delete_paths(
    paths: &[PathBuf],
    cancel: &CancelToken,
    sink: &mut dyn ProgressSink,
) -> Result<OpSummary> {
    let mut summary = OpSummary::default();
    for p in paths {
        cancel.check()?;
        let meta = stat_path(p)?;
        let s = delete_one(p, &meta, cancel, sink)?;
        summary.files_done += s.files_done;
        summary.dirs_done += s.dirs_done;
        summary.bytes_done += s.bytes_done;
    }
    Ok(summary)
}

fn delete_one(
    p: &Path,
    meta: &std::fs::Metadata,
    cancel: &CancelToken,
    sink: &mut dyn ProgressSink,
) -> Result<OpSummary> {
    let mut summary = OpSummary::default();
    if meta.file_type().is_symlink() || meta.is_file() {
        std::fs::remove_file(p).map_err(|e| Error::io(e, p))?;
        summary.files_done += 1;
        summary.bytes_done += if meta.is_file() { meta.len() } else { 0 };
        sink.progress(&Stats {
            files_done: summary.files_done,
            ..Default::default()
        })?;
        return Ok(summary);
    }
    let mut children: Vec<(PathBuf, std::fs::Metadata)> = Vec::new();
    for e in std::fs::read_dir(p).map_err(|e| Error::io(e, p))? {
        cancel.check()?;
        let e = e.map_err(|e| Error::io(e, p))?;
        let cp = e.path();
        let m = cp
            .symlink_metadata()
            .map_err(|e| Error::io(e, &cp))?;
        children.push((cp, m));
    }
    for (cp, m) in children {
        let s = delete_one(&cp, &m, cancel, sink)?;
        summary.files_done += s.files_done;
        summary.dirs_done += s.dirs_done;
        summary.bytes_done += s.bytes_done;
    }
    std::fs::remove_dir(p).map_err(|e| Error::io(e, p))?;
    summary.dirs_done += 1;
    Ok(summary)
}

/// Create nested directories; succeeds silently when they already exist.
pub fn mkdirs(path: &Path, cancel: &CancelToken) -> Result<()> {
    cancel.check()?;
    std::fs::create_dir_all(path).map_err(|e| Error::io(e, path))
}

/// Rename within the same directory (or move-and-rename across dirs).
/// `replace`=false refuses to clobber an existing destination.
pub fn rename(src: &Path, dst: &Path, replace: bool, cancel: &CancelToken) -> Result<()> {
    cancel.check()?;
    if !src.symlink_metadata().is_ok() {
        return Err(Error::NotFound(src.to_path_buf()));
    }
    if !replace && dst.symlink_metadata().is_ok() {
        return Err(Error::Exists(dst.to_path_buf()));
    }
    std::fs::rename(src, dst).map_err(|e| Error::io(e, dst))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::conflicts::PolicyResolver;
    use crate::progress::NullSink;

    fn tmpdir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("lf_ops_{}_{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn copy_move_verify_and_conflicts() {
        let base = tmpdir("copy");
        let src_dir = base.join("src");
        let dst_dir = base.join("dst");
        std::fs::create_dir_all(src_dir.join("nested/deeper")).unwrap();
        std::fs::create_dir_all(&dst_dir).unwrap();
        let big = vec![7u8; 300_000];
        std::fs::write(src_dir.join("nested/deeper/big.bin"), &big).unwrap();
        std::fs::write(src_dir.join("a.txt"), b"hello").unwrap();

        let cancel = CancelToken::new();
        let mut ui1 = Composed {
            sink: NullSink,
            resolver: PolicyResolver::new(ConflictDecision::KeepBoth),
        };

        // Copy
        let summary = copy_into(
            &[src_dir.join("nested")],
            &dst_dir,
            &mut CopyOptions {
                move_op: false,
                verify: true,
                cancel: &cancel,
                ui: &mut ui1,
            },
        )
        .unwrap();
        assert_eq!(summary.bytes_done, 300_000);
        let copied = std::fs::read(dst_dir.join("nested/deeper/big.bin")).unwrap();
        assert_eq!(copied.len(), 300_000);
        assert!(copied.iter().all(|&b| b == 7));

        // No temp files left behind.
        let leftovers: Vec<_> = std::fs::read_dir(&dst_dir)
            .unwrap()
            .filter_map(|e| e.ok())
            .map(|e| e.file_name().to_string_lossy().into_owned())
            .collect();
        assert!(
            !leftovers.iter().any(|n| n.ends_with(".lftmp")),
            "{leftovers:?}"
        );

        // Move
        let moved_to = base.join("moved");
        std::fs::create_dir_all(&moved_to).unwrap();
        let mut ui2 = Composed {
            sink: NullSink,
            resolver: PolicyResolver::new(ConflictDecision::Replace),
        };
        let summary = copy_into(
            &[dst_dir.join("nested")],
            &moved_to,
            &mut CopyOptions {
                move_op: true,
                verify: true,
                cancel: &cancel,
                ui: &mut ui2,
            },
        )
        .unwrap();
        assert_eq!(summary.bytes_done, 300_000);
        assert!(!dst_dir.join("nested/deeper/big.bin").exists());
        assert!(moved_to.join("nested/deeper/big.bin").exists());

        std::fs::remove_dir_all(&base).unwrap();
    }

    fn transfer(
        src: &Path,
        dest: &Path,
        move_op: bool,
        verify: bool,
        policy: ConflictDecision,
    ) -> Result<OpSummary> {
        let mut ui = Composed {
            sink: NullSink,
            resolver: PolicyResolver::new(policy),
        };
        copy_into(
            &[src.to_path_buf()],
            dest,
            &mut CopyOptions {
                move_op,
                verify,
                cancel: &CancelToken::new(),
                ui: &mut ui,
            },
        )
    }

    #[test]
    fn keep_both_preserves_original_and_transfers_once() {
        let base = tmpdir("keep_both");
        let src = base.join("a.txt");
        let out = base.join("out");
        std::fs::create_dir(&out).unwrap();
        for move_op in [false, true] {
            for verify in [false, true] {
                std::fs::write(&src, b"new").unwrap();
                std::fs::write(out.join("a.txt"), b"old").unwrap();
                let result = transfer(&src, &out, move_op, verify, ConflictDecision::KeepBothAll)
                    .unwrap();
                assert_eq!(result.files_done, 1);
                assert_eq!(std::fs::read(out.join("a.txt")).unwrap(), b"old");
                assert_eq!(std::fs::read(out.join("a (1).txt")).unwrap(), b"new");
                assert_eq!(src.exists(), !move_op);
                std::fs::remove_file(out.join("a (1).txt")).unwrap();
            }
        }
        std::fs::remove_dir_all(base).unwrap();
    }

    #[test]
    fn same_folder_replace_never_deletes_source() {
        let base = tmpdir("same_file");
        let src = base.join("a.txt");
        std::fs::write(&src, b"original").unwrap();
        for verify in [false, true] {
            assert!(transfer(&src, &base, true, verify, ConflictDecision::Replace).is_err());
            assert_eq!(std::fs::read(&src).unwrap(), b"original");
        }
        std::fs::remove_dir_all(base).unwrap();
    }

    #[test]
    fn refuses_nested_destination_before_writing() {
        let base = tmpdir("nested");
        let src = base.join("tree");
        let dest = src.join("child");
        std::fs::create_dir_all(&dest).unwrap();
        assert!(transfer(&src, &dest, false, true, ConflictDecision::Replace).is_err());
        assert!(!dest.join("tree").exists());
        std::fs::remove_dir_all(base).unwrap();
    }

    #[test]
    fn skipped_child_survives_move() {
        let base = tmpdir("skip");
        let src = base.join("tree");
        let dest = base.join("out");
        std::fs::create_dir_all(dest.join("tree")).unwrap();
        std::fs::create_dir(&src).unwrap();
        std::fs::write(src.join("a"), b"new").unwrap();
        std::fs::write(dest.join("tree/a"), b"old").unwrap();
        let result = transfer(&src, &dest, true, true, ConflictDecision::Skip).unwrap();
        assert_eq!(result.files_skipped, 1);
        assert_eq!(std::fs::read(src.join("a")).unwrap(), b"new");
        assert_eq!(std::fs::read(dest.join("tree/a")).unwrap(), b"old");
        std::fs::remove_dir_all(base).unwrap();
    }

    #[test]
    fn delete_recursive_skips_symlinks() {
        let base = tmpdir("delete");
        let root = base.join("root");
        std::fs::create_dir_all(root.join("sub")).unwrap();
        std::fs::write(root.join("sub/x"), b"x").unwrap();
        let outside = base.join("outside");
        std::fs::create_dir(&outside).unwrap();
        std::fs::write(outside.join("keep"), b"untouched").unwrap();
        #[cfg(unix)]
        std::os::unix::fs::symlink(&outside, root.join("link")).unwrap();
        let cancel = CancelToken::new();
        let mut sink = NullSink;
        delete_paths(std::slice::from_ref(&root), &cancel, &mut sink).unwrap();
        assert!(!root.exists());
        assert_eq!(std::fs::read(outside.join("keep")).unwrap(), b"untouched");
        std::fs::remove_dir_all(&base).unwrap();
    }

    #[test]
    fn cancelled_copy_cleans_temp() {
        let base = tmpdir("cancel");
        let src = base.join("f.bin");
        let dst_dir = base.join("out");
        std::fs::write(&src, vec![1u8; 4096]).unwrap();
        std::fs::create_dir_all(&dst_dir).unwrap();
        let cancel = CancelToken::new();
        let mut ui = Composed {
            sink: crate::progress::CancelAfter(0),
            resolver: PolicyResolver::new(ConflictDecision::Replace),
        };
        let r = copy_into(
            std::slice::from_ref(&src),
            &dst_dir,
            &mut CopyOptions {
                move_op: false,
                verify: true,
                cancel: &cancel,
                ui: &mut ui,
            },
        );
        assert!(matches!(r, Err(Error::Cancelled)));
        assert!(src.exists());
        assert_eq!(std::fs::read_dir(&dst_dir).unwrap().count(), 0);
        std::fs::remove_dir_all(&base).unwrap();
    }

    #[test]
    fn rename_refuses_existing_without_replace() {
        let base = tmpdir("rename");
        let a = base.join("a");
        let b = base.join("b");
        std::fs::write(&a, b"1").unwrap();
        std::fs::write(&b, b"2").unwrap();
        let cancel = CancelToken::new();
        assert!(matches!(
            rename(&a, &b, false, &cancel),
            Err(Error::Exists(_))
        ));
        rename(&a, &b, true, &cancel).unwrap();
        assert_eq!(std::fs::read(&b).unwrap(), b"1");
        std::fs::remove_dir_all(&base).unwrap();
    }
}
