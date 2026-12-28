//! Directory listing with filters and sort options.

use crate::entry::{sort_entries, FileEntry, SortOptions};
use crate::error::{Error, Result};
use std::path::Path;

#[derive(Clone, Debug, Default)]
pub struct ListOptions {
    pub show_hidden: bool,
    pub sort: SortOptions,
    /// Substring filter on the name (case-insensitive), empty = no filter.
    pub filter: String,
}

pub fn list_dir(path: &Path, opts: &ListOptions) -> Result<Vec<FileEntry>> {
    let rd = std::fs::read_dir(path).map_err(|e| {
        if e.kind() == std::io::ErrorKind::NotFound {
            Error::NotFound(path.to_path_buf())
        } else {
            Error::io(e, path)
        }
    })?;
    let filter_lc = opts.filter.to_lowercase();
    let mut out = Vec::new();
    for res in rd {
        let entry = match res {
            Ok(e) => e,
            // Skip entries that vanished or are unreadable; a listing should
            // not fail wholesale because one file raced a delete.
            Err(_) => continue,
        };
        let name = entry.file_name().to_string_lossy().into_owned();
        if !opts.show_hidden && super::util::is_hidden_name(entry.file_name().as_os_str()) {
            continue;
        }
        if !filter_lc.is_empty() && !name.to_lowercase().contains(&filter_lc) {
            continue;
        }
        let Ok(meta) = entry.metadata() else { continue };
        let p = entry.path();
        out.push(FileEntry::from_metadata(p, &meta, name));
    }
    sort_entries(&mut out, &opts.sort);
    Ok(out)
}

/// Count immediate children without building entries (used for footer stats).
pub fn child_count(path: &Path) -> Result<(u64, u64)> {
    // (items, directories)
    let rd = std::fs::read_dir(path).map_err(|e| {
        if e.kind() == std::io::ErrorKind::NotFound {
            Error::NotFound(path.to_path_buf())
        } else {
            Error::io(e, path)
        }
    })?;
    let (mut items, mut dirs) = (0u64, 0u64);
    for e in rd.flatten() {
        items += 1;
        if e.file_type().map(|t| t.is_dir()).unwrap_or(false) {
            dirs += 1;
        }
    }
    Ok((items, dirs))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::entry::{SortKey, SortOptions};

    fn tmpdir(name: &str) -> std::path::PathBuf {
        let d = std::env::temp_dir().join(format!("lf_listing_{}_{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn lists_sorts_and_filters() {
        let d = tmpdir("basic");
        std::fs::write(d.join("b.txt"), "xx").unwrap();
        std::fs::write(d.join(".hidden"), "h").unwrap();
        std::fs::write(d.join("a10.txt"), "xxxxxxxxxx").unwrap();
        std::fs::write(d.join("a2.txt"), "xxxx").unwrap();
        std::fs::create_dir(d.join("sub")).unwrap();

        let entries = list_dir(&d, &ListOptions::default()).unwrap();
        let names: Vec<&str> = entries.iter().map(|e| e.name.as_str()).collect();
        assert_eq!(names, vec!["sub", "a2.txt", "a10.txt", "b.txt"]); // dirs first, natural sort, hidden skipped

        let opts = ListOptions {
            show_hidden: true,
            sort: SortOptions {
                key: SortKey::Size,
                reverse: false,
                dirs_first: false,
            },
            ..Default::default()
        };
        let entries = list_dir(&d, &opts).unwrap();
        let names: Vec<&str> = entries.iter().map(|e| e.name.as_str()).collect();
        assert_eq!(names.first().copied(), Some("sub")); // dirs are size 0 with dirs_first=false
        assert_eq!(names[1], ".hidden"); // 1 byte
        assert_eq!(names.last().copied(), Some("a10.txt")); // 10 bytes

        let f = ListOptions {
            filter: "TXT".into(),
            ..Default::default()
        };
        let entries = list_dir(&d, &f).unwrap();
        assert_eq!(entries.len(), 3);
        std::fs::remove_dir_all(&d).unwrap();
    }

    #[test]
    fn missing_dir_is_not_found() {
        let e = list_dir(
            std::path::Path::new("/nonexistent-path-xyz"),
            &ListOptions::default(),
        )
        .unwrap_err();
        assert!(matches!(e, Error::NotFound(_)));
    }
}
