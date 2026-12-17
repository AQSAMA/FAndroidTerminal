# Paired Android terminal measurements

Only the opted-in **Android device integration** job runs this script. Keep its full
checkout and normal bootstrap. Run `bash tests/perf/prepare.sh` before
starting the AVD so neither build leaves the emulator idle during compilation.
This step verifies the two Debug package identities for each revision and stages
the checksums in private runner scratch space. In the same job, run
`bash tests/perf/paired.sh` to recheck both revisions and all four APKs before
the first install. Do not point it at a workstation or a user's phone.
The ordinary instrumentation runner excludes only that dedicated class using
`notClass`: the paired job runs it directly with a required argument on both builds.
Android's test report can otherwise count an unmet JUnit assumption as a failure.

The raw-terminal workload starts only after Terminal opens. The candidate
enters it from Runbook; the baseline opens an ordinary shell by default.
Neither the Runbook launch nor time to first useful result is measured here.
A separate functional CI test captures the app-only Runbook UI on that
disposable emulator with a fixed text example and a checked SHA-256 answer.

## Trial design

One disposable API 35 x86_64 Pixel 6 AVD runs **base, head, head, base** in order.
The base is `000253bcf89c83cb45772c82dde7eb41476d0d49`; the candidate is the
checked-out PR head. A detached checkout builds the base offline with the exact
same test file and only clean, matching, pinned dependency sources. The script
refuses a preinstalled target, installs each pair of Debug APKs afresh, grants
notifications, enables normal 1× platform animation scales and the software
keyboard, then uninstalls and restores the AVD settings. No shell, Linux image,
account or data is imported from outside the AVD.

Each trial launches the real MainActivity, binds its service and uses only fresh
App UID Android shells. Two distinct ANSI markers are painted by those shells,
not by injecting renderer state. Target discovery reads Compose semantics without a
test clock. Android receives real touch events at those bounds. All latencies start
just before injection/dispatch, after control discovery. A window
[frame-commit callback](https://developer.android.com/reference/android/view/ViewTreeObserver#registerFrameCommitCallback(java.lang.Runnable))
gates [PixelCopy](https://developer.android.com/reference/android/view/PixelCopy).
The endpoint is completion of the first readback that
**contains the expected change**, not an arbitrary next frame or a running flag.
Readback cost is included and reported separately for typing; do not subtract
percentiles. No pixels, shell text or keyboard contents are exported.

* **new_shell**: tap + in an already running app to the second shell's rendered
  marker. Includes polling for Running and sending/executing the marker command.
  Drop one warm-up, collect 10. Only the test-created second session is removed
  between samples. This is not a launcher cold-start measurement.
* **switch**: tap the alternate session to its rendered marker with the keyboard
  closed. **ctrl_tab**: send Ctrl+Tab directly to the focused Android editor with
  the keyboard up. Drop two warm-ups each, collect 20 and 10 respectively.
  ctrl_tab_ime_reopens counts trials where the IME was no longer visible 450 ms
  after the marker sample, including warmups. Reopen it before the next probe.
* **hardware_key** / **ime_commit**: alternate injected X key events and the
  focused editor's real InputConnection.commitText while the IME is visible.
  Wait for each echo to extend the coloured foreground glyphs; a resized empty
  row with a coloured background is not evidence of an input. Drop the first four
  strokes; retain 10 per path. This is not a tap on a particular keyboard app.
* **FrameMetrics**: separate, unprobed windows for 20 on-screen switches, five
  terminal-tap/system-Back IME cycles, and 120 single-character commits spaced
  by 12 ms plus dispatch time. **burst_120** records that submission interval,
  not key latency. After Enter the selected shell must confirm exactly 144
  characters (24 isolated + 120 burst) or the run fails.
* **Frame rows** are `[TOTAL_DURATION, DEADLINE, lostListenerReports]` in
  nanoseconds for the first two fields. Count durations over the Android frame's
  [own deadline](https://developer.android.com/reference/android/view/FrameMetrics#DEADLINE);
  if a budget is zero or negative, keep its frame duration, explicitly
  report it as unclassified and give lower/upper percentages across all rows.
  Do not treat an invalid deadline as either smooth or missed. Lost callbacks
  are a distinct observation gap, not dropped frames. This covers the app window during IME transitions, not the IME process
  or the compositor. It does not measure exact display drops or photon latency.

The optional `frame_stages_ns` table is indexed identically to the original
frame rows. Each row records the Android app window’s [FrameMetrics](https://developer.android.com/reference/android/view/FrameMetrics)
input handling, layout/measure, draw, sync and GPU durations, in that order.
The summary shows a separate distribution for each signal in each phase.
Zero work is a valid sample. Negative readings are unavailable and counted
separately. These activities need not be sequential. Do not add medians, infer
user-visible delays from these timings, or confuse the virtual GPU with hardware
on a phone. Historical reports without stages remain readable.

## Reproduce the report offline

In the **android-device-reports** artifact find `build/device-screenshots/paired/`.
Each trial has raw nanosecond values and frame rows. Recalculate with:

```sh
python3 tests/perf/compare.py trial "$directory/1-base.json"
python3 tests/perf/compare.py summary "$directory" 000253bcf89c83cb45772c82dde7eb41476d0d49 "$candidate_sha"
```

The summary pools both runs per revision, reports n, median and nearest-rank p95,
and prints signed head-minus-base differences. Inspect both orders for drift.
Only two burst intervals per revision exist; treat them as a pacing check.
No absent, failed, mixed-refresh or empty series is scored as zero. A failed
probe or an unsupported renderer means **not measured**, not a performance result.
Debug builds, shared host load, virtual GPU, readback and small samples limit
inference. Do not treat these numbers as physical phone or release-build evidence.

## Optional cold-process startup observation

After the interaction samples for each arm, before uninstall, the same opt-in
AVD starts only the disposable Debug launcher three times. Android's
[initial display guidance](https://developer.android.com/topic/performance/vitals/launch-time)
distinguishes a drawn first frame from useful content. Only successful cold
launches of that exact Activity count. The report includes six observations per
side or calls the comparison unavailable; it records numeric framework
`TotalTime` only, not a screen, log or launch intent. It is not a clean-install,
cold-file-cache, shell-ready, task-ready or physical-device result. The base
opens a shell while Runbook loads its project surface, so the first frames
also represent different useful work.

## Incomplete trials

After offline assembly the guarded disposable emulator receives a normal wake
event before each trial. It cannot unlock a device or dismiss a blocking dialog.
Launch timeouts report only Boolean readiness signals (interactive screen, window
focus, service binding and entry UI). A failed initial trial still fails the job.
No retry, fallback or timing extrapolation is used.
