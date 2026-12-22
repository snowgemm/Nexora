# Performance and storage-use profiling

**Status:** the profiling harnesses below run on every relevant CI change and their
measurements are published as workflow annotations and job-summary entries; the
baseline table in §3 records the numbers observed on GitHub-hosted runners.

## 1. What is measured

| Harness | Path | Where it runs |
| --- | --- | --- |
| `crates/nexora-core/tests/perf_profile.rs` | backup creation, verification, restore and SHA-256 streaming digest over a fixed synthetic corpus (32 MB incompressible + 32 MB compressible) | `Rust CI` on every push/PR touching `crates/**` (ubuntu + windows, both pinned toolchains) |
| `SafTransferProfileInstrumentedTest` | SAF fixture-provider → workspace import and workspace → provider export through `SafTreeGateway` (12 × 256 KiB synthetic documents) | `Android App and JNI CI` on the 4 KB emulator leg; results are read back from the `NexoraProfile` logcat tag |

Both harnesses are deterministic: the corpus is generated from a fixed seed, so
numbers are comparable run-to-run on the same runner class. They are regression
alarms and planning inputs, not hardware benchmarks.

## 2. Reading the output

Rust results (one line per measurement, `PROFILE <name> key=value …`):

- `mb_s` — throughput in decimal MB/s of source bytes processed.
- `pct_of_source` — archive size as a percentage of the source size (storage use).
  Incompressible input legitimately lands just above 100 % because of zip framing
  overhead; the test allows up to 105 %.

Android results (`PROFILE saf_import …` / `PROFILE saf_export …`) report the same
throughput fields for the SAF document-provider round trip, which is the dominant
cost of on-device backup/restore on scoped-storage Android versions.

## 3. Baseline (GitHub-hosted runners)

Recorded from CI annotations (rust run `50943281434`, pinned toolchain 1.100.1,
33.6 MB synthetic corpus of 80 files):

| Measurement | ubuntu-latest | windows-latest |
| --- | --- | --- |
| `create_backup` (incompressible) | 4.40 s → **7.6 MB/s** | 7.03 s → **4.8 MB/s** |
| `create_backup` (compressible) | 1.19 s → **28.1 MB/s** | 2.14 s → **15.7 MB/s** |
| `verify_backup` (incompressible) | 0.40 s → **84.2 MB/s** | 0.71 s → **47.0 MB/s** |
| `restore_backup` (incompressible) | 0.90 s → **37.2 MB/s** | 2.92 s → **11.5 MB/s** |
| SHA-256 streaming digest | 0.37 s → **90.9 MB/s** | 0.66 s → **50.6 MB/s** |
| Archive size, incompressible input | **100.1 %** of source (zip framing overhead) | 100.1 % |
| Archive size, compressible input | **0.6 %** of source (213 KB from 33.6 MB) | 0.6 % |

Android SAF path (fixture provider → workspace import / export of 3.1 MB across
14 documents, 4 KB emulator; CI run `50963894967`):

| Measurement | Result |
| --- | --- |
| `saf_import` (provider → workspace) | 0.124 s → **25.3 MB/s** |
| `saf_export` (workspace → provider) | 0.245 s → **12.8 MB/s** |

The SAF round trip is dominated by per-document pipe and binder overhead rather
than raw throughput; on emulator runs the same workload has measured 3–25 MB/s
depending on host load, so treat the SAF numbers as an order-of-magnitude
baseline with run-to-run variance.

Storage-use takeaway: world backups dominated by incompressible `db/` shards keep
roughly their full size on disk, while structured data compresses by ~165×; the
dominant runtime cost is deflate on incompressible input (create), while hashing
and verification stay an order of magnitude faster than creation.

Notes:

- Zip archives embed per-entry timestamps, so archive digests differ between runs;
  the bit-for-bit reproducibility claim in `docs/release-process.md` covers release
  binaries, source archives and `SHA256SUMS`, not backup archives.
- The Windows runner is roughly 1.5–2× slower than ubuntu for the same workload.

## 4. Reproducing locally

```bash
# Rust core (numbers print even though cargo captures passing-test stdout)
cargo test --workspace -- perf_profile --nocapture

# Android SAF path (requires a connected device or emulator)
./gradlew :app:connectedNightlyDebugAndroidTest
adb logcat -d -s NexoraProfile:I
```
