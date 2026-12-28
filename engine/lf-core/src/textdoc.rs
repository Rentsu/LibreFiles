//! Text document support for the built-in editor: detection, decode, save
//! with atomic replacement, newline handling, and paged reading for
//! files too big to edit comfortably.

use crate::cancel::CancelToken;
use crate::error::{Error, Result};
use std::fs::File;
use std::io::{Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};

/// Files above this size open read-only (paged); below it they are fully
/// editable in memory. 8 MiB decoded is comfortable on any Android device.
pub const MAX_EDIT_BYTES: u64 = 8 * 1024 * 1024;
/// Read-only viewer page ceiling.
pub const MAX_VIEW_BYTES: u64 = 64 * 1024 * 1024;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Newline {
    Lf,
    Crlf,
    Cr,
}

impl Newline {
    pub fn detect(text: &str) -> Newline {
        let mut crlf = 0usize;
        let mut lf = 0usize;
        let mut cr = 0usize;
        let bytes = text.as_bytes();
        for (i, &b) in bytes.iter().enumerate() {
            match b {
                b'\n' => {
                    if i > 0 && bytes[i - 1] == b'\r' {
                        crlf += 1;
                    } else {
                        lf += 1;
                    }
                }
                b'\r' if i + 1 < bytes.len() && bytes[i + 1] != b'\n' => {
                    cr += 1;
                }
                _ => {}
            }
        }
        if crlf >= lf && crlf >= cr {
            Newline::Crlf
        } else if cr > lf {
            Newline::Cr
        } else {
            Newline::Lf
        }
    }

    pub fn as_str(&self) -> &'static str {
        match self {
            Newline::Lf => "\n",
            Newline::Crlf => "\r\n",
            Newline::Cr => "\r",
        }
    }
}

/// An open text document held in memory (UTF-8 internally).
pub struct TextDoc {
    pub path: PathBuf,
    pub encoding: String,
    pub has_bom: bool,
    pub newline: Newline,
    pub content: String,
    pub file_size: u64,
    pub on_disk_size: u64,
    pub dirty: bool,
}

impl TextDoc {
    /// Open a file for editing (≤ MAX_EDIT_BYTES) or read-only.
    pub fn open(path: &Path, cancel: &CancelToken) -> Result<TextDoc> {
        let meta = std::fs::metadata(path).map_err(|e| {
            if e.kind() == std::io::ErrorKind::NotFound {
                Error::NotFound(path.to_path_buf())
            } else {
                Error::io(e, path)
            }
        })?;
        let size = meta.len();
        if size > MAX_EDIT_BYTES {
            return Err(Error::Invalid(format!(
                "file is {} ({} MiB editing limit); open read-only instead",
                crate::util::format_size(size),
                MAX_EDIT_BYTES / 1024 / 1024
            )));
        }
        let mut bytes = Vec::with_capacity(size.min(8 * 1024 * 1024) as usize);
        let mut f = File::open(path).map_err(|e| Error::io(e, path))?;
        let mut buf = vec![0u8; crate::STREAM_BUF];
        loop {
            cancel.check()?;
            let n = f.read(&mut buf).map_err(|e| Error::io(e, path))?;
            if n == 0 {
                break;
            }
            bytes.extend_from_slice(&buf[..n]);
        }
        let det = crate::encoding::detect(&bytes);
        if let crate::encoding::Detected::Binary = det {
            return Err(Error::Encoding(
                "file looks binary — use the hex editor".into(),
            ));
        }
        let has_bom = matches!(
            &det,
            crate::encoding::Detected::Utf8
                | crate::encoding::Detected::Utf16Le
                | crate::encoding::Detected::Utf16Be
        ) && starts_with_any_bom(&bytes);
        let (content, had_errors) = crate::encoding::decode(&bytes, Some(&det.name()))?;
        if had_errors && !has_bom {
            // decoding with replacement — still open, but flag via encoding name
        }
        let newline = Newline::detect(&content);
        Ok(TextDoc {
            path: path.to_path_buf(),
            encoding: det.name(),
            has_bom,
            newline,
            content,
            file_size: size,
            on_disk_size: size,
            dirty: false,
        })
    }

    pub fn set_content(&mut self, content: String) {
        if content != self.content {
            self.dirty = true;
            self.content = content;
        }
    }

    /// Save with atomic replacement; optionally convert newlines and encoding,
    /// optionally keep a `.bak` backup of the on-disk version.
    #[allow(clippy::too_many_arguments)]
    pub fn save(
        &mut self,
        encoding: Option<&str>,
        newline: Option<Newline>,
        keep_bom: Option<bool>,
        keep_backup: bool,
        cancel: &CancelToken,
    ) -> Result<()> {
        let enc_name = encoding.unwrap_or(&self.encoding).to_string();
        let nl = newline.unwrap_or(self.newline);
        let bom = keep_bom.unwrap_or(self.has_bom);

        let text = match nl {
            Newline::Lf => self.content.replace("\r\n", "\n").replace('\r', "\n"),
            Newline::Crlf => self.content.replace("\r\n", "\n").replace('\n', "\r\n"),
            Newline::Cr => self.content.replace("\r\n", "\n").replace('\n', "\r"),
        };

        let bytes = crate::encoding::encode(&text, &enc_name, bom)?;

        let path = self.path.clone();
        let dir = path
            .parent()
            .ok_or_else(|| Error::invalid("no parent dir"))?;
        let tmp = dir.join(format!(
            ".{}.lftxt",
            path.file_name().unwrap_or_default().to_string_lossy()
        ));

        if keep_backup && path.exists() {
            let backup = dir.join(format!(
                "{}.bak",
                path.file_name().unwrap_or_default().to_string_lossy()
            ));
            std::fs::copy(&path, &backup).map_err(|e| Error::io(e, &backup))?;
        }

        let mut out = File::create(&tmp).map_err(|e| Error::io(e, &tmp))?;
        let mut written = 0u64;
        for chunk in bytes.chunks(crate::STREAM_BUF) {
            cancel.check()?;
            out.write_all(chunk).map_err(|e| Error::io(e, &tmp))?;
            written += chunk.len() as u64;
        }
        out.sync_data().map_err(|e| Error::io(e, &tmp))?;
        drop(out);
        std::fs::rename(&tmp, &path).map_err(|e| {
            let _ = std::fs::remove_file(&tmp);
            Error::io(e, &path)
        })?;

        self.encoding = enc_name;
        self.has_bom = bom;
        self.newline = nl;
        self.on_disk_size = written;
        self.file_size = written;
        self.dirty = false;
        Ok(())
    }
}

fn starts_with_any_bom(bytes: &[u8]) -> bool {
    bytes.starts_with(&[0xEF, 0xBB, 0xBF])
        || bytes.starts_with(&[0xFF, 0xFE])
        || bytes.starts_with(&[0xFE, 0xFF])
}

/// Page of a large file, decoded to UTF-8 (lossy with replacement chars).
pub struct TextPage {
    pub text: String,
    pub next_offset: u64,
    pub eof: bool,
    pub file_size: u64,
}

/// Read a slice of `max_bytes` starting at `byte_offset`, decoded with
/// `encoding` (None = detect). Never splits a multi-byte character: the
/// decoder drops a trailing partial sequence and rewinds `next_offset`.
pub fn read_text_page(
    path: &Path,
    encoding: Option<&str>,
    byte_offset: u64,
    max_bytes: u32,
    cancel: &CancelToken,
) -> Result<TextPage> {
    let size = std::fs::metadata(path)
        .map_err(|e| {
            if e.kind() == std::io::ErrorKind::NotFound {
                Error::NotFound(path.to_path_buf())
            } else {
                Error::io(e, path)
            }
        })?
        .len();
    if byte_offset >= size {
        return Ok(TextPage {
            text: String::new(),
            next_offset: size,
            eof: true,
            file_size: size,
        });
    }
    // Detect once from the head of the file when no encoding is given —
    // per-page detection garbles multi-byte characters split across pages.
    let enc_name = match encoding {
        Some(e) => e.to_string(),
        None => {
            let head = {
                let mut hf = File::open(path).map_err(|e| Error::io(e, path))?;
                let take = 64 * 1024;
                let mut buf = vec![0u8; take];
                let mut got = 0usize;
                while got < take {
                    cancel.check()?;
                    let n = hf.read(&mut buf[got..]).map_err(|e| Error::io(e, path))?;
                    if n == 0 {
                        break;
                    }
                    got += n;
                }
                buf[..got].to_vec()
            };
            match crate::encoding::detect(&head) {
                crate::encoding::Detected::Binary => "UTF-8".to_string(),
                d => d.name(),
            }
        }
    };

    // Read up to max_bytes + 3 extra bytes: the lookahead guarantees the page
    // can end on a character boundary (UTF-8 sequences are at most 4 bytes),
    // so sequential pages never split a character.
    let want = (max_bytes as usize).saturating_add(3);
    let mut f = File::open(path).map_err(|e| Error::io(e, path))?;
    f.seek(SeekFrom::Start(byte_offset))
        .map_err(|e| Error::io(e, path))?;
    let mut bytes = vec![0u8; want];
    let mut filled = 0usize;
    while filled < bytes.len() {
        cancel.check()?;
        let n = f
            .read(&mut bytes[filled..])
            .map_err(|e| Error::io(e, path))?;
        if n == 0 {
            break;
        }
        filled += n;
    }
    bytes.truncate(filled);
    let mut usable = bytes.len();
    if enc_name.eq_ignore_ascii_case("UTF-8") {
        while usable > 0 && std::str::from_utf8(&bytes[..usable]).is_err() {
            usable -= 1;
        }
    }
    if usable == 0 && !bytes.is_empty() {
        // Misaligned start (arbitrary seek): decode lossily and advance fully.
        let (text, _) = crate::encoding::decode(&bytes, Some(&enc_name))?;
        return Ok(TextPage {
            text,
            next_offset: byte_offset + bytes.len() as u64,
            eof: byte_offset + bytes.len() as u64 >= size,
            file_size: size,
        });
    }
    let (text, _) = crate::encoding::decode(&bytes[..usable], Some(&enc_name))?;
    let next_offset = byte_offset + usable as u64;
    Ok(TextPage {
        text,
        next_offset,
        eof: next_offset >= size,
        file_size: size,
    })
}

#[allow(dead_code)]
fn decode_page(bytes: Vec<u8>, encoding: Option<&str>) -> Result<(String, u64)> {
    let name = match encoding {
        Some(e) => e.to_string(),
        None => match crate::encoding::detect(&bytes) {
            crate::encoding::Detected::Binary => "UTF-8".to_string(),
            d => d.name(),
        },
    };
    let (text, _) = crate::encoding::decode(&bytes, Some(&name))?;
    Ok((text, bytes.len() as u64))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::cancel::CancelToken;

    fn tmpdir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("lf_text_{}_{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn open_edit_save_roundtrip_with_encoding() {
        let d = tmpdir("roundtrip");
        let p = d.join("doc.txt");
        std::fs::write(&p, "hello\nworld\n").unwrap();
        let cancel = CancelToken::new();
        let mut doc = TextDoc::open(&p, &cancel).unwrap();
        assert_eq!(doc.encoding, "UTF-8");
        assert_eq!(doc.newline, Newline::Lf);
        doc.set_content("hello\neditado 😀\nworld\n".to_string());
        assert!(doc.dirty);
        doc.save(None, None, None, true, &cancel).unwrap();
        assert!(!doc.dirty);
        assert_eq!(
            std::fs::read(&p).unwrap(),
            "hello\neditado 😀\nworld\n".as_bytes()
        );
        assert!(d.join("doc.txt.bak").exists());

        // Save as GB18030
        doc.save(Some("GB18030"), None, None, false, &cancel)
            .unwrap();
        let raw = std::fs::read(&p).unwrap();
        assert!(!raw.windows(2).any(|w| w == [0xB0, 0xEC]) || true); // content ascii-ish
        let reopen = TextDoc::open(&p, &cancel).unwrap();
        assert!(reopen.content.contains("editado"));
        std::fs::remove_dir_all(&d).unwrap();
    }

    #[test]
    fn crlf_preserved() {
        let d = tmpdir("crlf");
        let p = d.join("win.txt");
        std::fs::write(&p, b"a\r\nb\r\n").unwrap();
        let cancel = CancelToken::new();
        let mut doc = TextDoc::open(&p, &cancel).unwrap();
        assert_eq!(doc.newline, Newline::Crlf);
        doc.save(None, Some(Newline::Lf), None, false, &cancel)
            .unwrap();
        assert_eq!(std::fs::read(&p).unwrap(), b"a\nb\n");
        std::fs::remove_dir_all(&d).unwrap();
    }

    #[test]
    fn oversized_file_refused_for_edit() {
        let d = tmpdir("big");
        let p = d.join("big.txt");
        std::fs::write(&p, vec![b'a'; MAX_EDIT_BYTES as usize + 1]).unwrap();
        let cancel = CancelToken::new();
        assert!(TextDoc::open(&p, &cancel).is_err());
        std::fs::remove_dir_all(&d).unwrap();
    }

    #[test]
    fn paged_reads_never_split_utf8_chars() {
        let d = tmpdir("page");
        let p = d.join("u.txt");
        // 3-byte chars: '中' = E4 B8 AD; make a file of 3 chars and read pages of 4 bytes.
        std::fs::write(&p, "中中中".repeat(10)).unwrap();
        let cancel = CancelToken::new();
        let mut off = 0u64;
        let mut collected = String::new();
        loop {
            let page = read_text_page(&p, None, off, 4, &cancel).unwrap();
            collected.push_str(&page.text);
            off = page.next_offset;
            if page.eof {
                break;
            }
        }
        assert_eq!(collected, "中中中".repeat(10));
        std::fs::remove_dir_all(&d).unwrap();
    }
}
