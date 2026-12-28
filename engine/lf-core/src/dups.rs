//! Duplicate file detection: size → prefix-hash → full-hash, three-phase
//! funnel to keep memory and IO bounded.

use crate::cancel::CancelToken;
use crate::error::Result;
use crate::hash::{hash_file, HashAlgo};
use crate::progress::{ProgressSink, Stats};
use std::collections::HashMap;
use std::io::Read;
use std::path::{Path, PathBuf};

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DuplicateGroup {
    /// All identical files (≥ 2 entries).
    pub paths: Vec<PathBuf>,
    pub size: u64,
    pub hash: String,
}

pub struct DupOptions {
    pub cancel: CancelToken,
    /// Skip files larger than this (bytes); 0 = unlimited.
    pub max_file_size: u64,
}

impl DupOptions {
    pub fn new(cancel: CancelToken) -> Self {
        DupOptions {
            cancel,
            max_file_size: 0,
        }
    }
}

/// Find duplicate files among `roots` (files or directories, walked
/// recursively). Zero-byte files are ignored.
pub fn find_duplicates(
    roots: &[PathBuf],
    opts: &DupOptions,
    progress: &mut dyn ProgressSink,
) -> Result<Vec<DuplicateGroup>> {
    // Phase 1: collect files by size.
    let mut by_size: HashMap<u64, Vec<PathBuf>> = HashMap::new();
    let mut stack: Vec<PathBuf> = roots.to_vec();
    let mut seen_dirs: HashMap<u64, ()> = HashMap::new();
    let mut walked = 0u64;
    while let Some(p) = stack.pop() {
        opts.cancel.check()?;
        let Ok(meta) = p.symlink_metadata() else {
            continue;
        };
        if meta.is_dir() {
            #[cfg(unix)]
            {
                use std::os::unix::fs::MetadataExt;
                let dev_ino = (meta.dev() << 32) | meta.ino();
                if seen_dirs.insert(dev_ino, ()).is_some() {
                    continue; // cycle guard
                }
            }
            if let Ok(rd) = std::fs::read_dir(&p) {
                for e in rd.flatten() {
                    stack.push(e.path());
                }
            }
            continue;
        }
        if meta.is_symlink() || !meta.is_file() {
            continue;
        }
        if meta.len() == 0 {
            continue;
        }
        if opts.max_file_size > 0 && meta.len() > opts.max_file_size {
            continue;
        }
        by_size.entry(meta.len()).or_default().push(p.clone());
        walked += 1;
        if walked % 64 == 0 {
            progress.progress(&Stats {
                files_done: walked,
                ..Default::default()
            })?;
        }
    }

    // Phase 2: same-size → compare first 4 KiB prefix.
    let mut candidates: Vec<(u64, Vec<PathBuf>)> = Vec::new();
    let mut sizes: Vec<u64> = by_size
        .iter()
        .filter(|(_, v)| v.len() > 1)
        .map(|(k, _)| *k)
        .collect();
    sizes.sort_unstable_by(|a, b| b.cmp(a)); // biggest first: most useful groups first
    for size in sizes {
        let group = &by_size[&size];
        let mut by_prefix: HashMap<Vec<u8>, Vec<PathBuf>> = HashMap::new();
        for p in group {
            opts.cancel.check()?;
            if let Ok(prefix) = read_prefix(p) {
                by_prefix.entry(prefix).or_default().push(p.clone());
            }
        }
        for (_, v) in by_prefix {
            if v.len() > 1 {
                candidates.push((size, v));
            }
        }
    }

    // Phase 3: prefix-equal → full SHA-256.
    let mut out = Vec::new();
    for (size, group) in candidates {
        opts.cancel.check()?;
        let mut by_hash: HashMap<String, Vec<PathBuf>> = HashMap::new();
        for p in &group {
            opts.cancel.check()?;
            match hash_file(p, HashAlgo::Sha256, &opts.cancel) {
                Ok(h) => by_hash.entry(h).or_default().push(p.clone()),
                Err(_) => continue, // unreadable file: not a provable duplicate
            }
        }
        for (h, v) in by_hash {
            if v.len() > 1 {
                out.push(DuplicateGroup {
                    paths: v,
                    size,
                    hash: h,
                });
            }
        }
    }
    out.sort_by(|a, b| {
        b.size
            .cmp(&a.size)
            .then_with(|| a.paths.len().cmp(&b.paths.len()))
    });
    Ok(out)
}

fn read_prefix(p: &Path) -> std::io::Result<Vec<u8>> {
    let mut f = std::fs::File::open(p)?;
    let mut buf = vec![0u8; 4096];
    let mut n = 0;
    loop {
        let r = f.read(&mut buf[n..])?;
        if r == 0 {
            break;
        }
        n += r;
        if n == buf.len() {
            break;
        }
    }
    buf.truncate(n);
    Ok(buf)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::progress::NullSink;

    fn tmpdir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("lf_dups_{}_{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn finds_and_groups_duplicates() {
        let d = tmpdir("basic");
        let a = d.join("a.bin");
        let b = d.join("sub/b.bin");
        let c = d.join("c.bin");
        let e = d.join("e.bin");
        std::fs::create_dir_all(b.parent().unwrap()).unwrap();
        let payload: Vec<u8> = (0..100_000u32).map(|i| (i % 251) as u8).collect();
        std::fs::write(&a, &payload).unwrap();
        std::fs::write(&b, &payload).unwrap();
        std::fs::write(&c, &payload).unwrap();
        std::fs::write(&e, b"different content entirely").unwrap();

        let mut prog = NullSink;
        let groups = find_duplicates(
            std::slice::from_ref(&d),
            &DupOptions::new(CancelToken::new()),
            &mut prog,
        )
        .unwrap();
        assert_eq!(groups.len(), 1);
        assert_eq!(groups[0].paths.len(), 3);
        assert_eq!(groups[0].size, 100_000);
        std::fs::remove_dir_all(&d).unwrap();
    }

    #[test]
    fn ignores_zero_byte_and_max_size() {
        let d = tmpdir("limits");
        std::fs::write(d.join("z1"), b"").unwrap();
        std::fs::write(d.join("z2"), b"").unwrap();
        std::fs::write(d.join("big1"), vec![9u8; 1000]).unwrap();
        std::fs::write(d.join("big2"), vec![9u8; 1000]).unwrap();
        let mut prog = NullSink;
        let groups = find_duplicates(
            std::slice::from_ref(&d),
            &DupOptions::new(CancelToken::new()),
            &mut prog,
        )
        .unwrap();
        assert_eq!(
            groups.len(),
            1,
            "zero-byte dupes ignored; the 1 KiB pair is still found"
        );
        let mut opts = DupOptions::new(CancelToken::new());
        opts.max_file_size = 500;
        let groups = find_duplicates(std::slice::from_ref(&d), &opts, &mut prog).unwrap();
        assert!(groups.is_empty(), "over-size files skipped");
        std::fs::remove_dir_all(&d).unwrap();
    }
}
