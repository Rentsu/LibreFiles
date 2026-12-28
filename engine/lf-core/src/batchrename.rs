//! Batch renaming engine: rules → preview with collision detection →
//! transactional apply with per-file results.

use crate::cancel::CancelToken;
use crate::error::{Error, Result};
use crate::progress::{ProgressSink, Stats};
use std::collections::HashSet;
use std::path::{Path, PathBuf};

#[derive(Clone, Debug, Default)]
pub struct RenameRules {
    /// Plain find/replace on the file stem.
    pub find: String,
    pub replace: String,
    pub case_sensitive: bool,
    /// Prepend/append to the stem.
    pub prefix: String,
    pub suffix: String,
    /// Renumber: pattern contains `{n}` → replaced with counter.
    /// When Some, find/replace are applied first, then numbering overrides
    /// the stem entirely if pattern is non-empty.
    pub renumber: Option<Renumber>,
    /// Pattern for numbering, e.g. "photo_{n}".
    pub renumber_pattern: Option<String>,
    /// Replace the extension ("" removes it). None keeps it.
    pub new_extension: Option<String>,
    pub lowercase: bool,
    pub uppercase: bool,
    /// Insert text at byte position in the stem (clamped to length).
    pub insert_at: Option<(usize, String)>,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Renumber {
    pub start: u64,
    pub step: u64,
    pub width: u8, // zero-pad width, 1..=10
}

#[derive(Clone, Debug)]
pub struct RenamePreview {
    pub old_path: PathBuf,
    pub new_path: PathBuf,
    /// None = ok, Some(reason) = invalid target.
    pub problem: Option<String>,
}

pub fn preview(dir: &Path, names: &[String], rules: &RenameRules) -> Vec<RenamePreview> {
    let mut out = Vec::with_capacity(names.len());
    let mut seen_targets: HashSet<String> = HashSet::new();
    let mut counter = rules.renumber.map(|r| r.start).unwrap_or(0);
    for name in names {
        let old_path = dir.join(name);
        let stem = stem_of(name);
        let ext = ext_of(name);

        let mut s = stem.clone();
        if !rules.find.is_empty() {
            s = if rules.case_sensitive {
                s.replace(&rules.find, &rules.replace)
            } else {
                replace_ci(&s, &rules.find, &rules.replace)
            };
        }
        if let Some((pos, text)) = &rules.insert_at {
            let pos = (*pos).min(s.chars().count());
            let mut ch: Vec<char> = s.chars().collect();
            for (i, c) in text.chars().enumerate() {
                ch.insert(pos + i, c);
            }
            s = ch.into_iter().collect();
        }
        if !rules.prefix.is_empty() {
            s = format!("{}{}", rules.prefix, s);
        }
        if !rules.suffix.is_empty() {
            s = format!("{}{}", s, rules.suffix);
        }
        if let Some(ren) = rules.renumber {
            let width = ren.width.clamp(1, 10) as usize;
            let pattern = rules.renumber_pattern.as_deref().unwrap_or("{n}");
            s = pattern.replace("{n}", &format!("{:0width$}", counter, width = width));
            counter += ren.step;
            // keep extension logic below; stem replaced by pattern result
        }
        let new_ext = match &rules.new_extension {
            Some(e) => strip_dot(e),
            None => ext,
        };
        let mut new_name = if new_ext.is_empty() {
            s
        } else {
            format!("{s}.{new_ext}")
        };
        // Case operations apply to the full name including the extension.
        // Lowercase wins when both are requested.
        if rules.lowercase {
            new_name = new_name.to_lowercase();
        } else if rules.uppercase {
            new_name = new_name.to_uppercase();
        }
        let new_path = dir.join(&new_name);

        let problem = if new_name.is_empty() {
            Some("empty name".into())
        } else if new_name != *name && new_path.symlink_metadata().is_ok() && old_path != new_path {
            Some("target already exists".into())
        } else if !seen_targets.insert(new_name.to_lowercase()) {
            Some("duplicate target in batch".into())
        } else if new_name.contains('/') || new_name.contains('\\') {
            Some("path separators are not allowed in file names".into())
        } else {
            None
        };
        out.push(RenamePreview {
            old_path,
            new_path,
            problem,
        });
    }
    out
}

/// Apply validated previews. Files whose preview has a problem are skipped.
/// Returns (renamed, failures); failures carry reasons.
pub fn apply(
    previews: &[RenamePreview],
    cancel: &CancelToken,
    sink: &mut dyn ProgressSink,
) -> Result<(u64, Vec<(String, String)>)> {
    let mut renamed = 0u64;
    let mut failures: Vec<(String, String)> = Vec::new();
    for (i, p) in previews.iter().enumerate() {
        cancel.check()?;
        if p.problem.is_some() {
            continue;
        }
        if p.old_path == p.new_path {
            continue;
        }
        match std::fs::rename(&p.old_path, &p.new_path) {
            Ok(()) => renamed += 1,
            Err(e) => failures.push((
                p.old_path.display().to_string(),
                Error::io(e, &p.new_path).to_string(),
            )),
        }
        sink.progress(&Stats {
            files_done: (i + 1) as u64,
            files_total: previews.len() as u64,
            ..Default::default()
        })?;
    }
    Ok((renamed, failures))
}

fn stem_of(name: &str) -> String {
    match name.rfind('.') {
        Some(idx) if idx > 0 && idx < name.len() - 1 => name[..idx].to_string(),
        _ => name.to_string(),
    }
}

fn ext_of(name: &str) -> String {
    match name.rfind('.') {
        Some(idx) if idx > 0 && idx < name.len() - 1 => name[idx + 1..].to_string(),
        _ => String::new(),
    }
}

fn strip_dot(e: &str) -> String {
    e.trim_start_matches('.').to_string()
}

fn replace_ci(s: &str, find: &str, replace: &str) -> String {
    let sl = s.to_lowercase();
    let fl = find.to_lowercase();
    let mut out = String::with_capacity(s.len());
    let mut rest = sl.as_str();
    let mut offset = 0usize;
    while let Some(pos) = rest.find(&fl) {
        out.push_str(&s[offset..offset + pos]);
        out.push_str(replace);
        offset += pos + find.len();
        rest = &sl[offset..];
    }
    out.push_str(&s[offset.min(s.len())..]);
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::progress::NullSink;

    fn tmpdir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("lf_rename_{}_{name}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn preview_renumber_and_replace() {
        let d = tmpdir("preview");
        for n in ["IMG_1.jpg", "IMG_2.jpg", "IMG_3.jpg"] {
            std::fs::write(d.join(n), b"x").unwrap();
        }
        let rules = RenameRules {
            find: "IMG".into(),
            replace: "photo".into(),
            renumber: Some(Renumber {
                start: 100,
                step: 5,
                width: 4,
            }),
            renumber_pattern: Some("photo_{n}".into()),
            ..Default::default()
        };
        let names: Vec<String> = vec!["IMG_1.jpg".into(), "IMG_2.jpg".into(), "IMG_3.jpg".into()];
        let pv = preview(&d, &names, &rules);
        assert_eq!(
            pv[0].new_path.file_name().unwrap().to_string_lossy(),
            "photo_0100.jpg"
        );
        assert_eq!(
            pv[1].new_path.file_name().unwrap().to_string_lossy(),
            "photo_0105.jpg"
        );
        assert!(pv.iter().all(|p| p.problem.is_none()));

        let cancel = CancelToken::new();
        let mut sink = NullSink;
        let (ok, fails) = apply(&pv, &cancel, &mut sink).unwrap();
        assert_eq!(ok, 3);
        assert!(fails.is_empty());
        assert!(d.join("photo_0105.jpg").exists());
        std::fs::remove_dir_all(&d).unwrap();
    }

    #[test]
    fn collision_detected() {
        let d = tmpdir("collision");
        std::fs::write(d.join("a.txt"), b"1").unwrap();
        std::fs::write(d.join("b.txt"), b"2").unwrap();
        // Both renamed to "same.txt" → second is a collision.
        let _rules = RenameRules {
            new_extension: None,
            ..Default::default()
        };
        let names: Vec<String> = vec!["a.txt".into(), "b.txt".into()];
        // Use suffix to force collision manually: not via rules; simulate by
        // renumbering both to the same pattern with step 0.
        let rules = RenameRules {
            renumber: Some(Renumber {
                start: 1,
                step: 0,
                width: 1,
            }),
            renumber_pattern: Some("same{n}".into()),
            ..Default::default()
        };
        let pv = preview(&d, &names, &rules);
        assert!(pv[0].problem.is_none());
        assert_eq!(pv[1].problem.as_deref(), Some("duplicate target in batch"));

        let cancel = CancelToken::new();
        let mut sink = NullSink;
        let (ok, _) = apply(&pv, &cancel, &mut sink).unwrap();
        assert_eq!(ok, 1); // only the clean one renamed
        std::fs::remove_dir_all(&d).unwrap();
    }

    #[test]
    fn ci_replace_and_case_ops() {
        let d = tmpdir("ci");
        let rules = RenameRules {
            find: "img".into(),
            replace: "Pic".into(),
            case_sensitive: false,
            uppercase: true,
            ..Default::default()
        };
        let pv = preview(&d, &["img_test.jpg".to_string()], &rules);
        assert_eq!(
            pv[0].new_path.file_name().unwrap().to_string_lossy(),
            "PIC_TEST.JPG"
        );
        std::fs::remove_dir_all(&d).unwrap();
    }
}
