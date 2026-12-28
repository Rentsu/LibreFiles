//! Storage analysis: recursive aggregation of sizes, counts, per-extension
//! breakdown and largest files. Bounded memory via hash maps of extensions
//! (bounded in practice by the number of distinct extensions) and a fixed
//! top-N largest list.

use crate::cancel::CancelToken;
use crate::error::Result;
use crate::progress::{ProgressSink, Stats};
use std::collections::HashMap;
use std::path::{Path, PathBuf};

#[derive(Clone, Debug, Default)]
pub struct ExtStat {
    pub ext: String,
    pub count: u64,
    pub size: u64,
}

#[derive(Clone, Debug, Default)]
pub struct Analysis {
    pub root: PathBuf,
    pub total_files: u64,
    pub total_dirs: u64,
    pub total_bytes: u64,
    pub app_bytes: u64, // files with no extension + hidden dirs (approx "app data")
    pub extensions: Vec<ExtStat>,
    pub largest: Vec<(PathBuf, u64)>,
    /// Top-level children of root with their subtree sizes.
    pub children: Vec<(PathBuf, u64, u64)>, // path, bytes, files
}

const TOP_N: usize = 20;

pub fn analyze(
    root: &Path,
    cancel: &CancelToken,
    progress: &mut dyn ProgressSink,
) -> Result<Analysis> {
    let mut a = Analysis {
        root: root.to_path_buf(),
        ..Default::default()
    };
    let mut ext_map: HashMap<String, (u64, u64)> = HashMap::new(); // ext → (count, bytes)
    let mut largest: Vec<(PathBuf, u64)> = Vec::new();
    let mut stack: Vec<PathBuf> = vec![root.to_path_buf()];
    let mut top_children: HashMap<PathBuf, (u64, u64)> = HashMap::new();

    while let Some(dir) = stack.pop() {
        cancel.check()?;
        let Ok(rd) = std::fs::read_dir(&dir) else {
            continue;
        };
        for e in rd.flatten() {
            cancel.check()?;
            let Ok(meta) = e.metadata() else { continue };
            let p = e.path();
            if meta.is_dir() {
                a.total_dirs += 1;
                stack.push(p.clone());
                continue;
            }
            if meta.is_symlink() || !meta.is_file() {
                continue;
            }
            let size = meta.len();
            a.total_files += 1;
            a.total_bytes += size;

            // Attribute to direct child of root for the breakdown chart.
            if dir != root {
                if let Some(top) = top_under(root, &p) {
                    let entry = top_children.entry(top).or_default();
                    entry.0 += size;
                    entry.1 += 1;
                }
            }

            let ext = p
                .extension()
                .map(|x| x.to_string_lossy().to_lowercase())
                .unwrap_or_default();
            if ext.is_empty() {
                a.app_bytes += size;
            }
            let slot = ext_map.entry(ext).or_default();
            slot.0 += 1;
            slot.1 += size;

            // Maintain a fixed-size top-N by insertion + occasional re-sort.
            largest.push((p, size));
            if largest.len() > TOP_N * 8 {
                largest.sort_by_key(|x| std::cmp::Reverse(x.1));
                largest.truncate(TOP_N);
            }
        }
        if a.total_files % 512 == 0 {
            progress.progress(&Stats {
                files_done: a.total_files,
                ..Default::default()
            })?;
        }
    }

    let mut exts: Vec<ExtStat> = ext_map
        .into_iter()
        .map(|(ext, (count, size))| ExtStat { ext, count, size })
        .collect();
    exts.sort_by_key(|x| std::cmp::Reverse(x.size));
    a.extensions = exts;

    largest.sort_by_key(|x| std::cmp::Reverse(x.1));
    largest.truncate(TOP_N);
    a.largest = largest;

    let mut children: Vec<(PathBuf, u64, u64)> = top_children
        .into_iter()
        .map(|(p, (bytes, files))| (p, bytes, files))
        .collect();
    children.sort_by_key(|x| std::cmp::Reverse(x.1));
    a.children = children.truncate_to_max(24);
    Ok(a)
}

fn top_under(root: &Path, p: &Path) -> Option<PathBuf> {
    let rel = p.strip_prefix(root).ok()?;
    rel.components().next().map(|c| root.join(c.as_os_str()))
}

trait TruncateMax {
    fn truncate_to_max(self, n: usize) -> Self;
}

impl<T> TruncateMax for Vec<T> {
    fn truncate_to_max(mut self, n: usize) -> Self {
        self.truncate(n);
        self
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::progress::NullSink;

    fn tmpdir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("lf_analyze_{}_{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn aggregates_counts_and_breakdown() {
        let d = tmpdir("basic");
        std::fs::create_dir_all(d.join("photos/2023")).unwrap();
        std::fs::write(d.join("photos/2023/a.jpg"), vec![1; 4096]).unwrap();
        std::fs::write(d.join("photos/2023/b.jpg"), vec![2; 1024]).unwrap();
        std::fs::write(d.join("notes.txt"), vec![3; 512]).unwrap();
        std::fs::write(d.join("noext"), vec![4; 128]).unwrap();

        let a = analyze(&d, &CancelToken::new(), &mut NullSink).unwrap();
        assert_eq!(a.total_files, 4);
        assert_eq!(a.total_dirs, 2);
        assert_eq!(a.total_bytes, 4096 + 1024 + 512 + 128);
        assert_eq!(a.extensions[0].ext, "jpg");
        assert_eq!(a.extensions[0].size, 5120);
        assert_eq!(a.largest[0].1, 4096);
        // children breakdown: photos/ subtree = 5120
        let photos = a
            .children
            .iter()
            .find(|(p, _, _)| p.ends_with("photos"))
            .unwrap();
        assert_eq!(photos.1, 5120);
        assert_eq!(photos.2, 2);
        std::fs::remove_dir_all(&d).unwrap();
    }
}
