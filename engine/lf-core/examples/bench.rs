
use std::{fs, io::Write, path::Path, time::Instant};
use lf_core::cancel::CancelToken;
use lf_core::hash::{hash_file, HashAlgo};
use lf_core::archive::zipwrite;
use lf_core::progress::NullSink;
use lf_core::copymove::copy_file_verified;
fn main() {
    let cancel = CancelToken::new();
    let dir = std::env::temp_dir().join("lf_bench");
    let _ = fs::remove_dir_all(&dir);
    fs::create_dir_all(&dir).unwrap();
    // 256 MiB pseudo-random file (poorly compressible, like real media)
    let big = dir.join("big.bin");
    {
        let mut f = fs::File::create(&big).unwrap();
        let mut seed: u64 = 0x12345678;
        let mut buf = vec![0u8; 1 << 20];
        for _ in 0..256 {
            for b in buf.iter_mut() {
                seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
                *b = (seed >> 33) as u8;
            }
            f.write_all(&buf).unwrap();
        }
    }
    let t0 = Instant::now();
    let h = hash_file(&big, HashAlgo::Sha256, &cancel).unwrap();
    let sha = t0.elapsed();
    let t0 = Instant::now();
    let _ = hash_file(&big, HashAlgo::Crc32, &cancel).unwrap();
    let crc = t0.elapsed();
    let t0 = Instant::now();
    copy_file_verified(&big, &dir.join("copy.bin"), 256 << 20, &cancel, &mut NullSink, true).unwrap();
    let copy = t0.elapsed();
    let t0 = Instant::now();
    zipwrite::create(&[big.clone()], &dir.join("out.zip"), 6, None, &cancel, &mut NullSink).unwrap();
    let zip = t0.elapsed();
    println!("sha256_256MiB = {:.2?} ({:.0} MB/s)", sha, 256.0 / sha.as_secs_f64());
    println!("crc32_256MiB  = {:.2?} ({:.0} MB/s)", crc, 256.0 / crc.as_secs_f64());
    println!("copy_verify_256MiB = {:.2?} ({:.0} MB/s, includes verify read)", copy, 256.0 / copy.as_secs_f64());
    println!("zip_deflate_l6_256MiB = {:.2?} ({:.0} MB/s)", zip, 256.0 / zip.as_secs_f64());
    println!("sha256 = {}", &h[..16]);
    fs::remove_dir_all(&dir).unwrap();
}
