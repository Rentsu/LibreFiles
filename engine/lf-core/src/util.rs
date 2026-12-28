//! Shared small utilities: safe path handling, natural sort, unique names,
//! human-readable sizes.

use std::path::{Component, Path, PathBuf};

/// Reject absolute paths, `..` components and backslash-based paths inside
/// archives. Returns a normalised, relative, forward-slash path.
pub fn sanitize_archive_path(raw: &str) -> crate::Result<PathBuf> {
    let forward = raw.replace('\\', "/");
    let p = Path::new(&forward);
    if p.is_absolute()
        || forward.starts_with('/')
        || forward.contains(':')
            && forward.contains('/')
            && (forward.as_bytes().get(1) == Some(&b':'))
    {
        return Err(crate::Error::UnsafePath(raw.to_string()));
    }
    let mut out = PathBuf::new();
    for comp in p.components() {
        match comp {
            Component::Normal(c) => out.push(c),
            Component::CurDir => {}
            // "." and ".." and absolute root are unsafe or meaningless here.
            _ => return Err(crate::Error::UnsafePath(raw.to_string())),
        }
    }
    if out.as_os_str().is_empty() {
        return Err(crate::Error::UnsafePath(raw.to_string()));
    }
    Ok(out)
}

/// True when a path component is a dot-file (hidden on Unix).
pub fn is_hidden_name(name: &std::ffi::OsStr) -> bool {
    name.to_string_lossy().starts_with('.')
}

/// Natural (human) comparison: digits compare as numbers, case-insensitive.
pub fn natural_cmp(a: &str, b: &str) -> std::cmp::Ordering {
    let ab = a.as_bytes();
    let bb = b.as_bytes();
    let (mut i, mut j) = (0usize, 0usize);
    use std::cmp::Ordering as O;
    while i < ab.len() && j < bb.len() {
        let (ca, cb) = (ab[i], bb[j]);
        if ca.is_ascii_digit() && cb.is_ascii_digit() {
            // read full digit runs
            let ai = i;
            let bj = j;
            while i < ab.len() && ab[i].is_ascii_digit() {
                i += 1;
            }
            while j < bb.len() && bb[j].is_ascii_digit() {
                j += 1;
            }
            let sa = &a[ai..i];
            let sb = &b[bj..j];
            let na: u128 = sa.parse().unwrap_or(u128::MAX);
            let nb: u128 = sb.parse().unwrap_or(u128::MAX);
            match na.cmp(&nb).then(sa.len().cmp(&sb.len())) {
                O::Equal => continue,
                other => return other,
            }
        }
        let la = ca.to_ascii_lowercase();
        let lb = cb.to_ascii_lowercase();
        match la.cmp(&lb) {
            O::Equal => {}
            other => return other,
        }
        i += 1;
        j += 1;
    }
    (ab.len() - i)
        .cmp(&(bb.len() - j))
        .then_with(|| a.to_lowercase().cmp(&b.to_lowercase()))
}

/// Generate `name (1).ext`, `name (2).ext` ... that does not exist in `dir`.
pub fn unique_name(dir: &Path, desired: &Path) -> PathBuf {
    let mut candidate = dir.join(desired.file_name().unwrap_or_default());
    if !candidate.symlink_metadata().is_ok() {
        return candidate;
    }
    let stem = desired
        .file_stem()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or_default();
    let ext = desired
        .extension()
        .map(|s| s.to_string_lossy().into_owned())
        .unwrap_or_default();
    for n in 1u32..=9999 {
        let name = if ext.is_empty() {
            format!("{stem} ({n})")
        } else {
            format!("{stem} ({n}).{ext}")
        };
        candidate = dir.join(name);
        if !candidate.symlink_metadata().is_ok() {
            return candidate;
        }
    }
    // Practically unreachable; fall back to a timestamped name.
    let ts = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_nanos())
        .unwrap_or(0);
    dir.join(format!("{stem} ({ts}){ext}"))
}

/// Format bytes for UI display (1024 base).
pub fn format_size(bytes: u64) -> String {
    const UNITS: [&str; 5] = ["B", "KB", "MB", "GB", "TB"];
    if bytes < 1024 {
        return format!("{bytes} B");
    }
    let mut v = bytes as f64;
    let mut u = 0;
    while v >= 1024.0 && u < UNITS.len() - 1 {
        v /= 1024.0;
        u += 1;
    }
    format!("{v:.1} {}", UNITS[u])
}

/// Days from 1970-01-01 for a civil date (Howard Hinnant's algorithm).
/// Used to convert archive timestamps to epoch millis.
pub fn days_from_civil(y: i32, m: u32, d: u32) -> i64 {
    let y = if m <= 2 { y as i64 - 1 } else { y as i64 };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = y - era * 400; // [0, 399]
    let mp = if m > 2 { m as i64 - 3 } else { m as i64 + 9 }; // [0, 11]
    let doy = (153 * mp + 2) / 5 + d as i64 - 1; // [0, 365]
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy; // [0, 146096]
    era * 146_097 + doe - 719_468
}

/// Format epoch milliseconds as a local-less ISO-ish string (UI may reformat).
pub fn format_mtime_ms(ms: u64) -> String {
    // Minimal UTC formatting without external crates.
    let secs = ms / 1000;
    let days = secs / 86400;
    let rem = secs % 86400;
    let (h, mi, s) = (rem / 3600, (rem % 3600) / 60, rem % 60);
    // civil-from-days algorithm (Howard Hinnant) for a correct UTC date.
    let z = days as i64 + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = if m <= 2 { y + 1 } else { y };
    format!("{y:04}-{m:02}-{d:02} {h:02}:{mi:02}:{s:02}")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn rejects_traversal() {
        assert!(sanitize_archive_path("../evil").is_err());
        assert!(sanitize_archive_path("a/../../evil").is_err());
        assert!(sanitize_archive_path("/abs/path").is_err());
        assert!(sanitize_archive_path("C:\\x\\y").is_err());
        assert!(sanitize_archive_path("a/./b.txt").is_ok());
        assert_eq!(
            sanitize_archive_path("a/./b.txt").unwrap(),
            PathBuf::from("a/b.txt")
        );
        assert!(sanitize_archive_path("a\\b\\c.txt").is_ok());
    }

    #[test]
    fn natural_order() {
        let mut v = ["f10.txt", "f2.txt", "f1.txt"];
        v.sort_by(|a, b| natural_cmp(a, b));
        assert_eq!(v, ["f1.txt", "f2.txt", "f10.txt"]);
        assert_eq!(natural_cmp("A.txt", "a.txt"), std::cmp::Ordering::Equal);
    }

    #[test]
    fn unique_names() {
        let dir = std::env::temp_dir();
        let base = dir.join(format!("lf_unique_test_{}", std::process::id()));
        std::fs::create_dir_all(&base).unwrap();
        let f = base.join("a.txt");
        std::fs::write(&f, b"x").unwrap();
        let u = unique_name(&base, &f);
        assert_eq!(u.file_name().unwrap().to_string_lossy(), "a (1).txt");
        std::fs::remove_dir_all(&base).unwrap();
    }

    #[test]
    fn size_and_mtime_format() {
        assert_eq!(format_size(512), "512 B");
        assert_eq!(format_size(2048), "2.0 KB");
        assert_eq!(format_size(1536 * 1024), "1.5 MB");
        assert_eq!(format_mtime_ms(0), "1970-01-01 00:00:00");
        assert!(format_mtime_ms(1_700_000_000_000).starts_with("2023-11-14"));
    }
}
