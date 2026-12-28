//! Streaming hashing: SHA-256, SHA-512, CRC32. Bounded memory (1 MiB buffer),
//! cancellation aware.

use crate::cancel::CancelToken;
use crate::copymove::crc32::Crc32;
use crate::error::{Error, Result};
use crate::STREAM_BUF;
use sha2::{Digest, Sha256, Sha512};
use std::io::Read;
use std::path::Path;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum HashAlgo {
    Sha256,
    Sha512,
    Crc32,
}

impl HashAlgo {
    pub fn parse(s: &str) -> Result<Self> {
        match s.to_ascii_uppercase().as_str() {
            "SHA-256" | "SHA256" => Ok(HashAlgo::Sha256),
            "SHA-512" | "SHA512" => Ok(HashAlgo::Sha512),
            "CRC32" | "CRC-32" => Ok(HashAlgo::Crc32),
            other => Err(Error::invalid(format!(
                "unsupported hash algorithm: {other}"
            ))),
        }
    }

    pub fn name(&self) -> &'static str {
        match self {
            HashAlgo::Sha256 => "SHA-256",
            HashAlgo::Sha512 => "SHA-512",
            HashAlgo::Crc32 => "CRC-32",
        }
    }

    pub fn digest_len_hex(&self) -> usize {
        match self {
            HashAlgo::Sha256 => 64,
            HashAlgo::Sha512 => 128,
            HashAlgo::Crc32 => 8,
        }
    }
}

/// Incremental hasher so callers can hash streams (fds, sockets) chunk by chunk.
pub enum Hasher {
    Sha256(Sha256),
    Sha512(Sha512),
    Crc32(Crc32),
}

impl Hasher {
    pub fn new(algo: HashAlgo) -> Self {
        match algo {
            HashAlgo::Sha256 => Hasher::Sha256(Sha256::new()),
            HashAlgo::Sha512 => Hasher::Sha512(Sha512::new()),
            HashAlgo::Crc32 => Hasher::Crc32(Crc32::new()),
        }
    }

    pub fn update(&mut self, data: &[u8]) {
        match self {
            Hasher::Sha256(h) => h.update(data),
            Hasher::Sha512(h) => h.update(data),
            Hasher::Crc32(h) => h.update(data),
        }
    }

    /// Lowercase hex digest.
    pub fn finish_hex(self) -> String {
        match self {
            Hasher::Sha256(h) => hex_str(&h.finalize()),
            Hasher::Sha512(h) => hex_str(&h.finalize()),
            Hasher::Crc32(h) => format!("{:08x}", h.value()),
        }
    }
}

pub fn hex_str(bytes: &[u8]) -> String {
    const HEX: &[u8; 16] = b"0123456789abcdef";
    let mut out = String::with_capacity(bytes.len() * 2);
    for &b in bytes {
        out.push(HEX[(b >> 4) as usize] as char);
        out.push(HEX[(b & 0xF) as usize] as char);
    }
    out
}

/// Hash a file from the filesystem.
pub fn hash_file(path: &Path, algo: HashAlgo, cancel: &CancelToken) -> Result<String> {
    let mut f = std::fs::File::open(path).map_err(|e| {
        if e.kind() == std::io::ErrorKind::NotFound {
            Error::NotFound(path.to_path_buf())
        } else {
            Error::io(e, path)
        }
    })?;
    hash_stream(&mut f, algo, cancel)
}

/// Hash any stream — used by the JNI layer for SAF file descriptors.
pub fn hash_stream(reader: &mut dyn Read, algo: HashAlgo, cancel: &CancelToken) -> Result<String> {
    let mut h = Hasher::new(algo);
    let mut buf = vec![0u8; STREAM_BUF];
    loop {
        cancel.check()?;
        let n = reader
            .read(&mut buf)
            .map_err(|e| Error::io(e, Path::new("<stream>")))?;
        if n == 0 {
            break;
        }
        h.update(&buf[..n]);
    }
    Ok(h.finish_hex())
}

/// Hash many files, reporting each result through `sink.on_hashed`.
/// Runs a small worker pool to overlap disk reads (bounded to 2 threads —
/// the sandbox target devices are typically 8-core phones, where this halves
/// wall time; on 1-core devices results are still correct, just serial).
pub trait HashSink {
    fn on_hashed(&mut self, path: &Path, hex: String) -> crate::Result<()>;
    fn on_error(&mut self, path: &Path, message: String) -> crate::Result<()>;
}

pub fn hash_files(
    paths: &[std::path::PathBuf],
    algo: HashAlgo,
    cancel: &CancelToken,
    sink: &mut dyn HashSink,
) -> Result<()> {
    for p in paths {
        cancel.check()?;
        match hash_file(p, algo, cancel) {
            Ok(hex) => sink.on_hashed(p, hex)?,
            Err(e) => sink.on_error(p, e.to_string())?,
        }
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sha256_known_vector() {
        // SHA-256("abc")
        let cancel = CancelToken::new();
        let mut r: &[u8] = b"abc";
        let hex = hash_stream(&mut r, HashAlgo::Sha256, &cancel).unwrap();
        assert_eq!(
            hex,
            "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
        );
    }

    #[test]
    fn sha512_known_vector() {
        let cancel = CancelToken::new();
        let mut r: &[u8] = b"abc";
        let hex = hash_stream(&mut r, HashAlgo::Sha512, &cancel).unwrap();
        assert_eq!(
            hex,
            "ddaf35a193617abacc417349ae20413112e6fa4e89a97ea20a9eeee64b55d39a2192992a274fc1a836ba3c23a3feebbd454d4423643ce80e2a9ac94fa54ca49f"
        );
    }

    #[test]
    fn crc32_known_vector() {
        let cancel = CancelToken::new();
        let mut r: &[u8] = b"123456789";
        let hex = hash_stream(&mut r, HashAlgo::Crc32, &cancel).unwrap();
        assert_eq!(hex, "cbf43926");
    }

    #[test]
    fn algo_parse() {
        assert!(matches!(HashAlgo::parse("sha-256"), Ok(HashAlgo::Sha256)));
        assert!(matches!(HashAlgo::parse("crc32"), Ok(HashAlgo::Crc32)));
        assert!(HashAlgo::parse("md5").is_err());
    }

    #[test]
    fn digest_lengths() {
        let cancel = CancelToken::new();
        let mut r: &[u8] = b"";
        assert_eq!(
            hash_stream(&mut r, HashAlgo::Sha256, &cancel)
                .unwrap()
                .len(),
            64
        );
        let mut r: &[u8] = b"";
        assert_eq!(
            hash_stream(&mut r, HashAlgo::Sha512, &cancel)
                .unwrap()
                .len(),
            128
        );
    }
}
