//! Performance and storage-use profiling harness (roadmap: performance profiling).
//!
//! Runs a fixed, deterministic synthetic corpus through the backup, verification,
//! restore and SHA-256 digest paths and emits one `PROFILE <name> key=value ...`
//! line per measurement. CI surfaces those lines as workflow annotations and job
//! summary entries; locally run with `cargo test --workspace -- perf_profile
//! --nocapture` (results are always mirrored to stdout).
//!
//! The corpus is intentionally modest so the test stays fast on hosted runners;
//! numbers are comparable across runs on the same runner class, not absolute
//! hardware benchmarks.

use std::fs;
use std::io::{BufReader, Write};
use std::path::{Path, PathBuf};
use std::time::Instant;

use nexora_core::backup::{BackupLimits, create_backup, restore_backup, verify_backup};
use nexora_core::digest::Sha256Digest;

const WORLDS: usize = 16;
const SHARDS_PER_WORLD: usize = 4;
const BYTES_PER_SHARD: usize = 512 * 1024;

fn synthetic_block(seed: usize, len: usize, repetitive: bool) -> Vec<u8> {
    if repetitive {
        // Highly compressible: a short repeating pattern derived from the seed.
        let pattern: Vec<u8> = (0..16)
            .map(|i| ((seed.wrapping_mul(31) + i) % 251) as u8)
            .collect();
        return (0..len).map(|i| pattern[i % pattern.len()]).collect();
    }
    // Incompressible but deterministic xorshift stream (worst-case zip input).
    let mut state = (seed as u64)
        .wrapping_mul(0x9E37_79B9_7F4A_7C15)
        .wrapping_add(0x1234_5678_9ABC_DEF1);
    let mut out = Vec::with_capacity(len);
    while out.len() < len {
        state ^= state << 13;
        state ^= state >> 7;
        state ^= state << 17;
        out.extend_from_slice(&state.to_le_bytes());
    }
    out.truncate(len);
    out
}

fn write_corpus(root: &Path, repetitive: bool) -> u64 {
    let mut total = 0_u64;
    for world in 0..WORLDS {
        let dir = root.join(format!("worlds/world-{world:03}"));
        fs::create_dir_all(dir.join("db")).expect("create world directory");
        let level = format!("level-data-for-world-{world}");
        fs::write(dir.join("level.dat"), level.as_bytes()).expect("write level.dat");
        total += level.len() as u64;
        for shard in 0..SHARDS_PER_WORLD {
            let data = synthetic_block(world * 100 + shard, BYTES_PER_SHARD, repetitive);
            fs::write(dir.join(format!("db/{shard:06}.ldb")), &data).expect("write shard");
            total += data.len() as u64;
        }
    }
    total
}

fn profile_output_path() -> PathBuf {
    if let Ok(explicit) = std::env::var("NEXORA_PROFILE_OUT") {
        return PathBuf::from(explicit);
    }
    let mut cursor = std::env::current_exe().ok();
    while let Some(dir) = cursor {
        if dir.file_name().is_some_and(|name| name == "target") {
            return dir.join("nexora-perf-profile.txt");
        }
        cursor = dir.parent().map(Path::to_path_buf);
    }
    std::env::temp_dir().join("nexora-perf-profile.txt")
}

fn mb_per_second(bytes: u64, seconds: f64) -> f64 {
    (bytes as f64 / 1_000_000.0) / seconds.max(1e-9)
}

fn emit(lines: &[String]) {
    let rendered = lines.join("\n");
    println!("{rendered}");
    if let Ok(explicit) = std::env::var("NEXORA_PROFILE_OUT") {
        let mut file = fs::File::create(explicit).expect("open profile output");
        writeln!(file, "{rendered}").expect("write profile output");
        return;
    }
    let path = profile_output_path();
    if let Some(parent) = path.parent() {
        let _ = fs::create_dir_all(parent);
    }
    let mut file = fs::File::create(&path).expect("open profile output");
    writeln!(file, "{rendered}").expect("write profile output");
}

#[test]
fn profiles_backup_storage_and_digest_throughput() {
    let source_random = tempfile::tempdir().expect("random corpus dir");
    let source_compressible = tempfile::tempdir().expect("compressible corpus dir");
    let output = tempfile::tempdir().expect("archive dir");

    let random_bytes = write_corpus(source_random.path(), false);
    let compressible_bytes = write_corpus(source_compressible.path(), true);
    let limits = BackupLimits::default();
    let mut lines = Vec::new();

    // --- Backup of incompressible data: throughput + storage-use (worst case) ---
    let archive_random = output.path().join("random.nexora.zip");
    let started = Instant::now();
    let created = create_backup(source_random.path(), &archive_random, &limits)
        .expect("create random backup");
    let create_seconds = started.elapsed().as_secs_f64();
    let archive_random_bytes = fs::metadata(&archive_random)
        .expect("archive metadata")
        .len();
    lines.push(format!(
        "PROFILE create_backup_random files={} source_mb={:.1} seconds={:.3} mb_s={:.1}",
        created.file_count,
        random_bytes as f64 / 1_000_000.0,
        create_seconds,
        mb_per_second(random_bytes, create_seconds),
    ));
    lines.push(format!(
        "PROFILE archive_ratio_random source_bytes={} archive_bytes={} pct_of_source={:.1}",
        random_bytes,
        archive_random_bytes,
        archive_random_bytes as f64 * 100.0 / random_bytes as f64,
    ));

    // --- Verification of the same archive ---
    let started = Instant::now();
    let verified = verify_backup(&archive_random, &limits).expect("verify random backup");
    let verify_seconds = started.elapsed().as_secs_f64();
    assert_eq!(verified.file_count, created.file_count);
    lines.push(format!(
        "PROFILE verify_backup_random files={} seconds={:.3} mb_s={:.1}",
        verified.file_count,
        verify_seconds,
        mb_per_second(random_bytes, verify_seconds),
    ));

    // --- Restore round-trip ---
    let restore_target = output.path().join("restored");
    let started = Instant::now();
    let restored =
        restore_backup(&archive_random, &restore_target, &limits).expect("restore random backup");
    let restore_seconds = started.elapsed().as_secs_f64();
    assert!(restored.file_count > 0);
    lines.push(format!(
        "PROFILE restore_backup_random files={} seconds={:.3} mb_s={:.1}",
        restored.file_count,
        restore_seconds,
        mb_per_second(random_bytes, restore_seconds),
    ));

    // --- SHA-256 digest throughput over the archive stream ---
    let file = fs::File::open(&archive_random).expect("open archive");
    let started = Instant::now();
    let digest = Sha256Digest::hash_reader(BufReader::new(file)).expect("hash archive");
    let hash_seconds = started.elapsed().as_secs_f64();
    lines.push(format!(
        "PROFILE sha256_reader bytes={} seconds={:.3} mb_s={:.1} digest={}",
        archive_random_bytes,
        hash_seconds,
        mb_per_second(archive_random_bytes, hash_seconds),
        digest.to_hex(),
    ));

    // --- Backup of compressible data: storage-use (best case) ---
    let archive_compressible = output.path().join("compressible.nexora.zip");
    let started = Instant::now();
    let created_compressed =
        create_backup(source_compressible.path(), &archive_compressible, &limits)
            .expect("create compressible backup");
    let compressible_seconds = started.elapsed().as_secs_f64();
    let archive_compressible_bytes = fs::metadata(&archive_compressible)
        .expect("archive metadata")
        .len();
    lines.push(format!(
        "PROFILE create_backup_compressible files={} source_mb={:.1} seconds={:.3} mb_s={:.1}",
        created_compressed.file_count,
        compressible_bytes as f64 / 1_000_000.0,
        compressible_seconds,
        mb_per_second(compressible_bytes, compressible_seconds),
    ));
    lines.push(format!(
        "PROFILE archive_ratio_compressible source_bytes={} archive_bytes={} pct_of_source={:.1}",
        compressible_bytes,
        archive_compressible_bytes,
        archive_compressible_bytes as f64 * 100.0 / compressible_bytes as f64,
    ));

    // Sanity: ratios stay within bounds and throughput is non-zero.
    for line in &lines {
        if let Some(pct) = line.split("pct_of_source=").nth(1) {
            let value: f64 = pct.parse().expect("ratio is numeric");
            // Incompressible input legitimately lands slightly above 100 % because
            // of zip framing overhead; anything beyond 105 % would be a regression.
            assert!(
                (0.0..=105.0).contains(&value),
                "ratio out of range: {value}"
            );
        }
        if let Some(mbps) = line.split("mb_s=").nth(1) {
            let value: f64 = mbps
                .split_whitespace()
                .next()
                .unwrap_or("0")
                .parse()
                .unwrap_or(0.0);
            assert!(value > 0.0, "throughput must be positive: {line}");
        }
    }

    emit(&lines);
}
