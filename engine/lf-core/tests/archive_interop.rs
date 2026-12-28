//! Cross-tool validation of the hand-written ZIP writer:
//! `python -m zipfile` must read our STORE/DEFLATE/ZipCrypto archives.
//! Skipped (with a notice) when python3 is unavailable.

use std::path::PathBuf;
use std::process::Command;

fn tmpdir(name: &str) -> PathBuf {
    let d = std::env::temp_dir().join(format!("lf_interop_{}_{name}", std::process::id()));
    let _ = std::fs::remove_dir_all(&d);
    std::fs::create_dir_all(&d).unwrap();
    d
}

fn python_available() -> bool {
    Command::new("python3")
        .arg("-c")
        .arg("import zipfile")
        .output()
        .map(|o| o.status.success())
        .unwrap_or(false)
}

fn python_read_zip(zip: &PathBuf, password: Option<&str>) -> String {
    let mut cmd = Command::new("python3");
    let script = match password {
        Some(pw) => format!(
            "import zipfile\nz = zipfile.ZipFile({zip:?})\nprint(z.read('secret.txt', pwd={pw}.encode()).decode())\n",
            zip = zip,
            pw = format!("{pw:?}") // quoted python string literal
        ),
        None => format!(
            "import zipfile\nz = zipfile.ZipFile({zip:?})\nprint(z.read('secret.txt').decode())\n"
        ),
    };
    cmd.arg("-c").arg(script);
    let out = cmd.output().expect("python3 run");
    assert!(
        out.status.success(),
        "python zipfile failed: {}",
        String::from_utf8_lossy(&out.stderr)
    );
    String::from_utf8_lossy(&out.stdout).trim().to_string()
}

#[test]
fn python_reads_our_zips() {
    if !python_available() {
        eprintln!("python3 unavailable — interop test skipped");
        return;
    }
    use lf_core::archive::zipwrite;
    use lf_core::cancel::CancelToken;
    use lf_core::progress::NullSink;

    // 1. Plain stored file.
    let d = tmpdir("plain");
    std::fs::write(d.join("secret.txt"), b"stored payload").unwrap();
    let z1 = d.join("plain.zip");
    zipwrite::create(
        &[d.join("secret.txt")],
        &z1,
        0,
        None,
        &CancelToken::new(),
        &mut NullSink,
    )
    .unwrap();
    assert_eq!(python_read_zip(&z1, None), "stored payload");

    // 2. Deflated file.
    let d2 = tmpdir("deflate");
    std::fs::write(d2.join("secret.txt"), vec![b'A'; 50_000]).unwrap();
    let z2 = d2.join("deflate.zip");
    zipwrite::create(
        &[d2.join("secret.txt")],
        &z2,
        6,
        None,
        &CancelToken::new(),
        &mut NullSink,
    )
    .unwrap();
    let text = python_read_zip(&z2, None);
    assert_eq!(text.len(), 50_000);

    // 3. ZipCrypto-encrypted file (store + deflate).
    let d3 = tmpdir("enc");
    std::fs::write(d3.join("secret.txt"), b"classified content").unwrap();
    let z3 = d3.join("enc.zip");
    zipwrite::create(
        &[d3.join("secret.txt")],
        &z3,
        6,
        Some("pw123"),
        &CancelToken::new(),
        &mut NullSink,
    )
    .unwrap();
    assert_eq!(python_read_zip(&z3, Some("pw123")), "classified content");

    // 4. Wrong password must fail in python too.
    let mut cmd = Command::new("python3");
    cmd.arg("-c").arg(format!(
        "import zipfile\nz = zipfile.ZipFile({zip:?})\ntry:\n    z.read('secret.txt', pwd=b'wrong')\n    print('DECRYPTED')\nexcept Exception as e:\n    print('REJECTED', type(e).__name__)\n",
        zip = z3
    ));
    let out = cmd.output().unwrap();
    let stdout = String::from_utf8_lossy(&out.stdout);
    assert!(
        stdout.contains("REJECTED")
            || stdout.contains("RuntimeError")
            || stdout.contains("BadZipFile"),
        "wrong password must not decrypt: {stdout}"
    );

    for dir in [d, d2, d3] {
        std::fs::remove_dir_all(&dir).unwrap();
    }
}
