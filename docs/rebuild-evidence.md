# Rebuild scope and reproducible evidence

The comparison point is `000253bcf89c83cb45772c82dde7eb41476d0d49`. See
[the path-by-path inventory](rebuild-coverage.tsv). Its SHA column is the **original blob**.
From a full checkout, run `python3 scripts/check_rebuild.py` after staging changes.
The verifier matches original paths and blobs, checks that every replacement exists in
the index and detects modified files labeled preserved or vice versa. It verifies mapping,
**not** review quality, amount of redesign or correctness.

## Reading the inventory

- **Restructured / redesigned:** responsibilities redistributed or a replacement surface,
  asset or guide. Existing identifiers and public contracts can remain.
- **Refactored / integrated:** modified in place, with some original implementation
  retained. This includes compatibility-sensitive build, theme and translation contracts.
- **Test rework / extension:** preserve regressions and expand assertions or fixtures.
  A new test does not imply the original test body was rewritten.
- **Provenance:** retain existing attributions and supply the new pins and notices.
- **Protected / historical / license / generated / upstream:** preserve exact bytes.
  These include repository policy, the trusted signing and event boundary, earlier
  decisions and reviews, vendor evidence, upstream assets, and the Gradle wrapper.
  Do not rewrite prior observations, licensing terms or trust roots to increase churn.

This is a source migration ledger, not a percentage-complete report. Additions such as
the virtual machine, service operation coordinator, read-only browser and Android tools
are tracked by Git alongside the baseline mapping.

## Host measurements, not Android device results

Identical values were checked in both implementations. Each row reports a different
operation; ratios are baseline divided by candidate, not a whole-app score. These
short warm synthetic workloads are sensitive to scheduling and JIT behavior. They
exclude startup, network, gesture/IME, rendering and device storage latency.

| Operation | Baseline | Candidate | Ratio |
| --- | ---: | ---: | ---: |
| 70k package rows, 1 choice, eligibility | 3.010 ms | 0.509 ms | 5.92× |
| Same, 10 choices | 16.715 ms | 0.629 ms | 26.59× |
| Same, 100 choices | 173.123 ms | 0.893 ms | 193.88× |
| Queue 20k one-byte callbacks during a stalled write | 16.610 ms | 0.641 ms | 25.91× |
| Parse 32k APT records | 87.97 ms | 60.27 ms | 1.46× |
| Rank 32k search results | 42.93 ms | 25.91 ms | 1.66× |
| Export 1,000 small files | 16.33 ms | 7.30 ms | 2.24× |
| Extract and clean up 1,000 tar.gz entries | 65.12 ms | 21.52 ms | 3.03× |

| JVM allocation for same operation | Baseline | Candidate | Ratio |
| --- | ---: | ---: | ---: |
| APT metadata | 121,317,112 B | 37,772,432 B | 3.21× |
| Search relevance | 1,849,376 B | 698,688 B | 2.65× |
| Export | 69,625,680 B | 2,154,872 B | 32.31× |
| Tar and cleanup | 141,674,024 B | 3,252,184 B | 43.56× |

### Reproduce

Use Kotlin/JVM 2.4.20 and JDK 17 on Linux, a writable POSIX filesystem and the pinned
dependency jars. Collect samples on the same host and alternate baseline and candidate.
Host resources were shared; these medians are observations, not performance guarantees.

- [Package selection](../app/src/test/java/io/github/aqsama/fandroidterminal/PackageSelectionTest.kt):
  invoke the companion `main` with the test runtime classpath. The old filtering algorithm
  and new selector process identical deterministic package identities, alternating execution
  order for six warmups and nine measured pairs. This does not measure package installation.
- [Input queue](../tests/native/TerminalInputBenchmark.kt): follow the source header.
  Five separate JVMs (384 MiB heap, two active processors), six warmups then nine measurement
  pairs alternating order in each. Median of the five per-process medians, not the best run.
  Main: 14,758 / 17,111 / 16,610 / 15,886 / 22,670 µs. Rebuild: 668 / 642 / 641 / 570 / 467 µs.
  With the writer blocked, the original channel had
  19,936 suspended senders vs none in the bounded queue. Both drained 20,000 bytes. This
  does not model typical interactive typing. The rebuilt writer received two batches rather
  than 20,000 after the stall. Full 16 KiB pages change hands without another copy. A new byte
  wakes the writer immediately rather than waiting for the page to fill.
- [Storage](../tests/native/StorageBenchmark.kt): build the same harness against a clean
  base and candidate using XZ 1.10, `-Xmx512m -XX:ActiveProcessorCount=2`.
  Median of three alternating base/candidate run pairs. Per process: three warmups + seven
  samples for APT and search, two warmups + five samples for export and extraction. Bytes
  are allocations measured by HotSpot's thread allocation counter, not resident or peak RAM.
- Run `bash scripts/test-native-host.sh` with `JAVA_HOME` set. Real PTY checks include
  dimensions, input, control signals and exit status. Injecting 64 grant and 64 fork failures
  previously grew the host descriptor count by 128; the rebuilt path had zero net growth.

### Android acceptance still required

Use [the phone checklist](phone-acceptance.md). Compare the same build type, device,
thermal state and profiles; record cold startup, input-to-display and output throughput
independently, with sample count, median and p95. Include session reattachment, rotation,
IME resizing, real WebView support, permission denial and interrupted operations. Neither
JVM screenshots nor a desktop browser establish those outcomes.
