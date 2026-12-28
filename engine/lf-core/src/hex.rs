//! Hex-editor support: paged reads, in-place byte writes with backup,
//! byte-pattern search (hex or ASCII), streaming and cancellable.

use crate::cancel::CancelToken;
use crate::error::{Error, Result};
use crate::progress::{ProgressSink, Stats};
use crate::STREAM_BUF;
use std::fs::OpenOptions;
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};

/// Refuse to back up files larger than this (backup = full copy).
pub const MAX_BACKUP_BYTES: u64 = 512 * 1024 * 1024;

pub fn file_size(path: &Path) -> Result<u64> {
    Ok(std::fs::metadata(path)
        .map_err(|e| {
            if e.kind() == std::io::ErrorKind::NotFound {
                Error::NotFound(path.to_path_buf())
            } else {
                Error::io(e, path)
            }
        })?
        .len())
}

/// Read a page of bytes at `offset`. Clamps to file size.
pub fn read_page(path: &Path, offset: u64, len: u32, cancel: &CancelToken) -> Result<Vec<u8>> {
    let size = file_size(path)?;
    if offset >= size {
        return Ok(Vec::new());
    }
    let want = ((len as u64).min(size - offset)) as usize;
    let mut f = std::fs::File::open(path).map_err(|e| Error::io(e, path))?;
    f.seek(SeekFrom::Start(offset))
        .map_err(|e| Error::io(e, path))?;
    let mut out = vec![0u8; want];
    let mut got = 0usize;
    while got < want {
        cancel.check()?;
        let n = f.read(&mut out[got..]).map_err(|e| Error::io(e, path))?;
        if n == 0 {
            break;
        }
        got += n;
    }
    out.truncate(got);
    Ok(out)
}

/// Make a one-time backup `name.hexbak` next to the file (before first edit).
pub fn make_backup(path: &Path) -> Result<Option<PathBuf>> {
    let size = file_size(path)?;
    if size > MAX_BACKUP_BYTES {
        return Ok(None); // too big to back up; caller decides to proceed
    }
    let dir = path.parent().ok_or_else(|| Error::invalid("no parent"))?;
    let backup = dir.join(format!(
        "{}.hexbak",
        path.file_name().unwrap_or_default().to_string_lossy()
    ));
    if backup.exists() {
        return Ok(Some(backup)); // keep the earliest backup, never overwrite it
    }
    crate::copymove::copy_file_verified(
        path,
        &backup,
        size,
        &CancelToken::new(),
        &mut crate::progress::NullSink,
        true,
    )?;
    Ok(Some(backup))
}

/// Overwrite bytes in place at `offset` (no insert/append by design).
/// Writes are fsynced. Refuses when the write would extend the file.
pub fn write_bytes(path: &Path, offset: u64, data: &[u8], cancel: &CancelToken) -> Result<u64> {
    let size = file_size(path)?;
    if offset.saturating_add(data.len() as u64) > size {
        return Err(Error::invalid(
            "hex editing is overwrite-only: cannot write past end of file",
        ));
    }
    if data.is_empty() {
        return Ok(0);
    }
    let mut f = OpenOptions::new()
        .write(true)
        .open(path)
        .map_err(|e| Error::io(e, path))?;
    f.seek(SeekFrom::Start(offset))
        .map_err(|e| Error::io(e, path))?;
    for chunk in data.chunks(STREAM_BUF) {
        cancel.check()?;
        f.write_all(chunk).map_err(|e| Error::io(e, path))?;
    }
    f.sync_data().map_err(|e| Error::io(e, path))?;
    Ok(data.len() as u64)
}

/// Parse a hex string ("DEADBEEF", with optional spaces) to bytes.
pub fn parse_hex(text: &str) -> Result<Vec<u8>> {
    let cleaned: String = text.chars().filter(|c| !c.is_whitespace()).collect();
    if cleaned.len() % 2 != 0 {
        return Err(Error::invalid("hex string must have even length"));
    }
    let mut out = Vec::with_capacity(cleaned.len() / 2);
    let chars: Vec<char> = cleaned.chars().collect();
    for i in (0..chars.len()).step_by(2) {
        let hi = chars[i]
            .to_digit(16)
            .ok_or_else(|| Error::invalid(format!("bad hex char '{}'", chars[i])))?;
        let lo = chars[i + 1]
            .to_digit(16)
            .ok_or_else(|| Error::invalid(format!("bad hex char '{}'", chars[i + 1])))?;
        out.push(((hi << 4) | lo) as u8);
    }
    Ok(out)
}

/// Find all occurrences of `pattern`, streaming with overlap, up to `max`.
/// Returns absolute offsets. Big-endian pattern semantics = exact bytes.
pub fn search(
    path: &Path,
    pattern: &[u8],
    max: usize,
    cancel: &CancelToken,
    sink: &mut dyn ProgressSink,
) -> Result<Vec<u64>> {
    if pattern.is_empty() {
        return Err(Error::invalid("empty search pattern"));
    }
    let size = file_size(path)?;
    let mut f = std::fs::File::open(path).map_err(|e| Error::io(e, path))?;
    let mut hits = Vec::new();
    let overlap = pattern.len() - 1;
    let mut carry: Vec<u8> = Vec::with_capacity(STREAM_BUF + overlap);
    let mut base: u64 = 0;
    let mut scanned: u64 = 0;
    let mut buf = vec![0u8; STREAM_BUF];
    loop {
        cancel.check()?;
        let n = f.read(&mut buf).map_err(|e| Error::io(e, path))?;
        if n == 0 {
            break;
        }
        carry.extend_from_slice(&buf[..n]);
        // Search within carry (excluding the tail overlap region to avoid
        // double-reporting matches that span chunk boundaries).
        let searchable_end = carry.len().saturating_sub(overlap);
        for i in 0..searchable_end {
            if carry[i..i + pattern.len()] == *pattern {
                hits.push(base + i as u64);
                if hits.len() >= max {
                    return Ok(hits);
                }
            }
        }
        scanned += n as u64;
        base += searchable_end as u64;
        // keep the tail overlap for the next round
        if carry.len() > overlap {
            carry.drain(..carry.len() - overlap);
        } else if n == 0 {
            break;
        }
        sink.progress(&Stats {
            files_done: 0,
            files_total: 1,
            bytes_done: scanned,
            bytes_total: size,
        })?;
    }
    // Final tail (no more data coming): search the remaining overlap region.
    if carry.len() >= pattern.len() {
        for i in 0..=carry.len() - pattern.len() {
            if carry[i..i + pattern.len()] == *pattern {
                hits.push(base + i as u64);
                if hits.len() >= max {
                    break;
                }
            }
        }
    }
    Ok(hits)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::progress::NullSink;

    fn tmpdir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("lf_hex_{}_{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn read_write_and_backup() {
        let d = tmpdir("rw");
        let p = d.join("f.bin");
        let data: Vec<u8> = (0..8192u32).map(|i| (i % 256) as u8).collect();
        std::fs::write(&p, &data).unwrap();

        let cancel = CancelToken::new();
        let page = read_page(&p, 0, 100, &cancel).unwrap();
        assert_eq!(page.len(), 100);
        let mid = read_page(&p, 8000, 1000, &cancel).unwrap();
        assert_eq!(mid.len(), 192, "page clamps to file size");

        let backup = make_backup(&p).unwrap().unwrap();
        assert!(backup.exists());
        assert_eq!(std::fs::read(&backup).unwrap(), data);

        // Overwrite first two bytes
        write_bytes(&p, 0, &[0xDE, 0xAD], &cancel).unwrap();
        let after = read_page(&p, 0, 4, &cancel).unwrap();
        assert_eq!(after, vec![0xDE, 0xAD, 2, 3]);
        // Backup still holds the original
        assert_eq!(std::fs::read(&backup).unwrap()[0], 0);

        // Write past EOF must be refused
        assert!(write_bytes(&p, 8192, &[1], &cancel).is_err());
        std::fs::remove_dir_all(&d).unwrap();
    }

    #[test]
    fn hex_parsing() {
        assert_eq!(parse_hex("DEADBEEF").unwrap(), vec![0xDE, 0xAD, 0xBE, 0xEF]);
        assert_eq!(
            parse_hex("de ad be ef").unwrap(),
            vec![0xDE, 0xAD, 0xBE, 0xEF]
        );
        assert!(parse_hex("abc").is_err());
        assert!(parse_hex("zz").is_err());
    }

    #[test]
    fn search_finds_pattern_across_chunks() {
        let d = tmpdir("search");
        let p = d.join("s.bin");
        let mut data = vec![0u8; STREAM_BUF + 100];
        let needle = b"NEEDLE!";
        let at1 = 100;
        let at2 = STREAM_BUF - 4; // spans the chunk boundary
        let at3 = STREAM_BUF + 50;
        data[at1..at1 + needle.len()].copy_from_slice(needle);
        data[at2..at2 + needle.len()].copy_from_slice(needle);
        data[at3..at3 + needle.len()].copy_from_slice(needle);
        std::fs::write(&p, &data).unwrap();

        let cancel = CancelToken::new();
        let mut sink = NullSink;
        let hits = search(&p, needle, 100, &cancel, &mut sink).unwrap();
        assert_eq!(
            hits,
            vec![at1 as u64, at2 as u64, at3 as u64],
            "boundary-spanning matches must be found exactly once"
        );
        std::fs::remove_dir_all(&d).unwrap();
    }
}
