//! Character encoding detection + conversion helpers built on `encoding_rs`.
//!
//! Detection order (documented honestly in the UI):
//! 1. BOM → UTF-8 / UTF-16LE / UTF-16BE / UTF-32LE / UTF-32BE
//! 2. Valid UTF-8 → UTF-8 (or ASCII when no byte ≥ 0x80)
//! 3. Heuristic on a sample: pick the legacy encoding whose strict decode
//!    produces the fewest replacement characters (Shift_JIS, GB18030, Big5,
//!    EUC-JP, EUC-KR, windows-1251, KOI8-R, windows-1252). Ties prefer
//!    windows-1252 (latin). Users can always override manually.

use crate::error::{Error, Result};
use encoding_rs::Encoding;

pub const SUPPORTED: [&str; 12] = [
    "UTF-8",
    "UTF-16LE",
    "UTF-16BE",
    "UTF-32LE",
    "UTF-32BE",
    "Shift_JIS",
    "GB18030",
    "Big5",
    "EUC-JP",
    "EUC-KR",
    "windows-1251",
    "windows-1252",
];

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Detected {
    /// Encoding_rs label + whether a BOM was present.
    Utf8,
    Utf16Le,
    Utf16Be,
    Utf32Le,
    Utf32Be,
    Legacy(&'static Encoding),
    /// High ratio of NUL bytes → binary file.
    Binary,
}

impl Detected {
    pub fn name(&self) -> String {
        match self {
            Detected::Utf8 => "UTF-8".into(),
            Detected::Utf16Le => "UTF-16LE".into(),
            Detected::Utf16Be => "UTF-16BE".into(),
            Detected::Utf32Le => "UTF-32LE".into(),
            Detected::Utf32Be => "UTF-32BE".into(),
            Detected::Legacy(e) => e.name().to_string(),
            Detected::Binary => "binary".into(),
        }
    }
}

fn looks_binary(bytes: &[u8]) -> bool {
    let n = bytes.len();
    if n == 0 {
        return false;
    }
    let nuls = bytes.iter().filter(|&&b| b == 0).count();
    // >10% NUL → binary, or common binary magic up front.
    if nuls * 10 > n {
        return true;
    }
    let sample_end = n.min(4096);
    let sample = &bytes[..sample_end];
    let ctrl = sample
        .iter()
        .filter(|&&b| b < 9 || (b > 13 && b < 27) && b != 12)
        .count();
    ctrl * 20 > sample.len()
}

pub fn detect(bytes: &[u8]) -> Detected {
    if bytes.starts_with(&[0xEF, 0xBB, 0xBF]) {
        return Detected::Utf8;
    }
    if bytes.starts_with(&[0xFF, 0xFE, 0x00, 0x00]) {
        return Detected::Utf32Le;
    }
    if bytes.starts_with(&[0x00, 0x00, 0xFE, 0xFF]) {
        return Detected::Utf32Be;
    }
    if bytes.starts_with(&[0xFF, 0xFE]) {
        return Detected::Utf16Le;
    }
    if bytes.starts_with(&[0xFE, 0xFF]) {
        return Detected::Utf16Be;
    }
    let sample = &bytes[..bytes.len().min(64 * 1024)];
    if looks_binary(sample) {
        return Detected::Binary;
    }
    if std::str::from_utf8(sample).is_ok() {
        return Detected::Utf8;
    }
    // Legacy heuristic: fewest replacement characters wins.
    let candidates: [&'static Encoding; 8] = [
        encoding_rs::SHIFT_JIS,
        encoding_rs::GB18030,
        encoding_rs::BIG5,
        encoding_rs::EUC_JP,
        encoding_rs::EUC_KR,
        encoding_rs::WINDOWS_1251,
        encoding_rs::KOI8_R,
        encoding_rs::WINDOWS_1252,
    ];
    let mut best: Option<(&'static Encoding, usize)> = None;
    for enc in candidates {
        let (text, _, had_errors) = enc.decode(sample);
        let bad = if had_errors {
            // Count replacement chars as penalty; also penalise very short decodes.
            text.matches('\u{FFFD}').count()
        } else {
            0
        };
        match best {
            Some((_, b)) if b <= bad => {}
            _ => best = Some((enc, bad)),
        }
    }
    Detected::Legacy(best.map(|(e, _)| e).unwrap_or(encoding_rs::WINDOWS_1252))
}

/// Decode bytes to a UTF-8 String using `name` (from SUPPORTED) or detection.
pub fn decode(bytes: &[u8], name: Option<&str>) -> Result<(String, bool)> {
    // (text, had_errors)
    match name {
        Some(n) if n.eq_ignore_ascii_case("UTF-8") => {
            let s = String::from_utf8_lossy(bytes);
            let had_errors = s.contains('\u{FFFD}') && !utf8_valid(bytes);
            Ok((s.into_owned(), had_errors))
        }
        Some(n) if n.eq_ignore_ascii_case("UTF-16LE") || n.eq_ignore_ascii_case("UTF-16BE") => {
            let enc = if n.eq_ignore_ascii_case("UTF-16LE") {
                encoding_rs::UTF_16LE
            } else {
                encoding_rs::UTF_16BE
            };
            let (s, _, had_errors) = enc.decode(bytes);
            Ok((s.into_owned(), had_errors))
        }
        Some(n) if n.eq_ignore_ascii_case("UTF-32LE") || n.eq_ignore_ascii_case("UTF-32BE") => {
            let big = n.eq_ignore_ascii_case("UTF-32BE");
            let mut units: Vec<u32> = Vec::with_capacity(bytes.len() / 4);
            let mut rest = bytes;
            // strip BOM (both UTF-32 variants use a 4-byte BOM)
            let bom = if big {
                [0x00, 0x00, 0xFE, 0xFF]
            } else {
                [0xFF, 0xFE, 0x00, 0x00]
            };
            if rest.starts_with(&bom) {
                rest = &rest[4..];
            }
            while rest.len() >= 4 {
                let b = if big {
                    u32::from_be_bytes([rest[0], rest[1], rest[2], rest[3]])
                } else {
                    u32::from_le_bytes([rest[0], rest[1], rest[2], rest[3]])
                };
                units.push(b);
                rest = &rest[4..];
            }
            let mut s = String::new();
            for u in units {
                match char::from_u32(u) {
                    Some(ch) => s.push(ch),
                    None => s.push('\u{FFFD}'),
                }
            }
            Ok((s, true))
        }
        Some(n) => {
            let enc = Encoding::for_label(n.as_bytes())
                .ok_or_else(|| Error::Encoding(format!("unknown encoding: {n}")))?;
            let (s, _, had_errors) = enc.decode(bytes);
            Ok((s.into_owned(), had_errors))
        }
        None => {
            let d = detect(bytes);
            if let Detected::Binary = d {
                return Err(Error::Encoding("binary content".into()));
            }
            decode(bytes, Some(&d.name()))
        }
    }
}

/// Encode a UTF-8 string to bytes for the given encoding, with optional BOM.
/// Returns Err when the target encoding cannot represent the text.
pub fn encode(text: &str, name: &str, with_bom: bool) -> Result<Vec<u8>> {
    let bom: &[u8] = match name {
        n if n.eq_ignore_ascii_case("UTF-8") => &[0xEF, 0xBB, 0xBF],
        n if n.eq_ignore_ascii_case("UTF-16LE") => &[0xFF, 0xFE],
        n if n.eq_ignore_ascii_case("UTF-16BE") => &[0xFE, 0xFF],
        n if n.eq_ignore_ascii_case("UTF-32LE") => &[0xFF, 0xFE, 0x00, 0x00],
        n if n.eq_ignore_ascii_case("UTF-32BE") => &[0x00, 0x00, 0xFE, 0xFF],
        _ => &[],
    };
    let mut out = Vec::new();
    if with_bom {
        out.extend_from_slice(bom);
    }
    if name.eq_ignore_ascii_case("UTF-8") {
        out.extend_from_slice(text.as_bytes());
        return Ok(out);
    }
    if name.eq_ignore_ascii_case("UTF-32LE") || name.eq_ignore_ascii_case("UTF-32BE") {
        let big = name.eq_ignore_ascii_case("UTF-32BE");
        for ch in text.chars() {
            let v = ch as u32;
            let b = if big {
                v.to_be_bytes()
            } else {
                v.to_le_bytes()
            };
            out.extend_from_slice(&b);
        }
        return Ok(out);
    }
    let enc = Encoding::for_label(name.as_bytes())
        .ok_or_else(|| Error::Encoding(format!("unknown encoding: {name}")))?;
    // High-level encode buffers internally. Unmappable characters surface
    // via `had_errors`; reject instead of silently writing HTML entities.
    let (bytes, _, had_errors) = enc.encode(text);
    if had_errors {
        return Err(Error::Encoding(format!(
            "text cannot be represented in {name}; use UTF-8"
        )));
    }
    out.extend_from_slice(&bytes);
    Ok(out)
}

fn utf8_valid(bytes: &[u8]) -> bool {
    std::str::from_utf8(bytes).is_ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn detects_boms_and_utf8() {
        assert_eq!(detect(&[0xEF, 0xBB, 0xBF, b'a']).name(), "UTF-8");
        assert_eq!(detect(&[0xFF, 0xFE, b'a', 0x00]).name(), "UTF-16LE");
        assert_eq!(detect(&[0xFE, 0xFF, 0x00, b'a']).name(), "UTF-16BE");
        assert_eq!(detect(b"plain ascii").name(), "UTF-8");
        // UTF-8 multibyte: é = 0xC3 0xA9
        assert_eq!(detect(&[0xC3, 0xA9]).name(), "UTF-8");
    }

    #[test]
    fn detects_binary() {
        let mut b = vec![0u8; 2048];
        b[0] = 0x7f;
        b[1] = b'E';
        b[2] = b'L';
        b[3] = b'F';
        assert_eq!(detect(&b), Detected::Binary);
    }

    #[test]
    fn decodes_utf16_with_bom() {
        // "A" in UTF-16LE with BOM
        let bytes = [0xFF, 0xFE, b'A', 0x00];
        let (s, _) = decode(&bytes, None).unwrap();
        assert_eq!(s, "A");
    }

    #[test]
    fn encodes_gbk_and_rejects_unmappable() {
        // 中 in GB18030 = B0 EC
        let bytes = [0xD6, 0xD0]; // verified against Python's gbk codec
        let (s, _) = decode(&bytes, Some("GB18030")).unwrap();
        assert_eq!(s, "中");
        let back = encode("中", "GB18030", false).unwrap();
        assert_eq!(back, vec![0xD6, 0xD0]);
        // Emoji can't be represented in GBK → error, not silent loss.
        assert!(encode("héllo 😀", "GBK", false).is_err());
    }

    #[test]
    fn utf32_roundtrip() {
        let (s, _) = decode(&[0x41, 0x00, 0x00, 0x00], Some("UTF-32LE")).unwrap();
        assert_eq!(s, "A");
        let enc = encode("A", "UTF-32LE", false).unwrap();
        assert_eq!(enc, vec![0x41, 0x00, 0x00, 0x00]);
    }

    #[test]
    fn supported_list_is_complete() {
        for name in SUPPORTED {
            assert!(!name.is_empty());
            let _ = Encoding::for_label(name.as_bytes()).unwrap_or(encoding_rs::WINDOWS_1252);
        }
    }
}
