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
  decisions and reviews, vendor evidence, upstream assets, and the Gradle wrapper executable.\n  Only its properties were regenerated to retry network timeouts twice,\n  with the same HTTPS URL and distribution digest.
  Do not rewrite prior observations, licensing terms or trust roots to increase churn.

This is a source migration ledger, not a percentage-complete report. Additions such as
the virtual machine, service operation coordinator, read-only browser and Android tools
are tracked by Git alongside the baseline mapping.

**Whole-tree status:** this is **not** a clean reimplementation of every first-party
file. In particular, the legacy optional provider interface and lifecycle
(`IRemoteTerminal.aidl`, `RemoteTerminal.kt`), root-only compatibility entry
(`RootChroot.kt`, `chroot.c`), and parts of the terminal renderer adapter
(`TerminalSurface.kt`) still carry implementation from the baseline. Work on the
app-permission shell, project notebooks and isolated VM does not depend on granting
any of these additional authorities. The release workflows have not been rewritten.

### Project boundaries

- A folder handoff from Files to Runbook requires a currently observed directory,
  the same foreground owner and a ready Linux workspace. It changes the destination;
  it does not open a shell, send input, close a session or launch a task.
- Switching workspaces keeps incomplete tasks in Activity memory, separated by guest
  ID and working folder. They do not enter backups or saved instance state. A full
  draft shelf must refuse a new destination rather than evict another edit.
- Only an explicitly reviewed built-in Linux check can keep a temporary text-only
  receipt and release its own console. A timed-out reader, missing EOF, truncated
  output, selected or archived console, changed owner, or full shelf blocks this.
  Android commands and arbitrary scripts require a separate release decision.
- An editor return shortcut identifies an editor instance, not just a filename.
  Returning is not authorization to write. Recheck exclusive ownership and file
  contents at save. Recovery-copy dates are file metadata, not decrypted text.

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

## First paired Android run: checkpoint 61962e3

[Run 84, device job](https://github.com/AQSAMA/FAndroidTerminal/actions/runs/49935495951/job/153910028972)
completed [four matched trials](../tests/perf/README.md) on a single disposable
Pixel 6 profile, x86_64 API 35, 60 Hz, both builds Debug. The base above and
`61962e31a83f2d5f3f83ad51278830b514178add` ran ABBA. The subsequent functional
suite failed one test: immediate keyboard reopening after Back. These are not
results for any newer UI, a physical phone, or a release APK.

| Visible response, including PixelCopy | Per side | Main median / p95 ms | Checkpoint median / p95 ms |
| --- | ---: | ---: | ---: |
| New shell, tap + to synthetic command output | 20 | 630.5 / 943.1 | 652.7 / 853.7 |
| Tap another session | 40 | 270.5 / 404.9 | 227.5 / 332.8 |
| Ctrl+Tab with IME | 20 | 115.4 / 168.2 | 100.0 / 139.5 |
| Hardware key echo | 20 | 89.7 / 101.5 | 51.9 / 75.7 |
| InputConnection commit echo | 20 | 82.9 / 96.8 | 53.6 / 89.1 |
| Readback cost during key tests | 40 | 53.3 / 64.3 | 23.5 / 53.8 |

The new-shell median was **worse**. Readback cost differed substantially:
do not subtract percentiles or interpret these as pure input latency. Neither
build required an IME reopen across the 24 Ctrl+Tab trials including warmups.

Separate, unprobed app-window frame durations:

| Activity | Main median / p95 ms | Checkpoint median / p95 ms | Main / checkpoint over deadline |
| --- | ---: | ---: | ---: |
| Opening and hiding the IME | 173.4 / 258.9 | 139.2 / 260.3 | 160/161 (99.4%) / 192/216 (88.9%) |
| Burst typing | 106.6 / 155.3 | 91.7 / 136.1 | 265/273 (97.1%) / 246/276 (89.1%) |
| Switching | 116.8 / 185.6 | 54.5 / 139.7 | 87.7–94.2% / 67.9–70.6% |

For switching, 334/381 and 358/527 frames missed their deadlines and
25 and 14 had nonpositive budgets, respectively. The bounds account for all
unclassified frames. No listener reports were lost. These are app-window
deadline misses, not compositor drop counts. Both builds missed most deadlines
on this emulator; these results do not establish smoothness on a phone.

## Runbook checkpoint on the same Android test design

[CI 86](https://github.com/AQSAMA/FAndroidTerminal/actions/runs/49942374669/job/153933664737)
paired the pinned base with `4160afe` on its own fresh AVD. Compare the two
columns within this run only. The four trial arms finished. The later functional
suite failed the CI-only screen capture pipe and a Back check. The workload
starts inside the full terminal, not at Runbook launch. It does not measure
time to first task, nor can it establish that one design is better.

| Response, including PixelCopy | Per side | Main median / p95 ms | Runbook checkpoint median / p95 ms |
| --- | ---: | ---: | ---: |
| New shell → synthetic output | 20 | 645.7 / 847.0 | 642.5 / 978.3 |
| Hardware key echo | 20 | 92.6 / 102.9 | 60.9 / 96.1 |
| InputConnection commit echo | 20 | 87.3 / 95.3 | 52.2 / 62.0 |
| Readback component in echo tests | 40 | 54.3 / 63.4 | 26.6 / 52.4 |
| Ctrl+Tab with IME | 20 | 107.4 / 118.6 | 116.6 / 165.4 |

New-shell p95 and Ctrl+Tab regressed. Readback cost differed substantially.
Unprobed burst-typing windows missed 259/264 vs 232/250 deadlines; IME
windows missed 164/168 vs 172/179. This is poor frame pacing on both Debug
builds, not proof of phone responsiveness or a whole-app multiple.

### Android acceptance still required

Use [the phone checklist](phone-acceptance.md). Compare the same build type, device,
thermal state and profiles; record cold startup, input-to-display and output throughput
independently, with sample count, median and p95. Include session reattachment, rotation,
IME resizing, real WebView support, permission denial and interrupted operations. Neither
JVM screenshots nor a desktop browser establish those outcomes.
