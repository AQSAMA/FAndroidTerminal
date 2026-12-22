#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Pin validation and reproducible summaries. No device or network needed for reporting."""
import json
from math import ceil
from pathlib import Path
from statistics import median
import subprocess
import sys

STAGES = ("input", "layout", "draw", "sync", "gpu")
ORDER = ("1-base", "2-head", "3-head", "4-base")
COUNTS = {"new_shell": 10, "switch": 20, "ctrl_tab": 10, "hardware_key": 10, "ime_commit": 10,
          "readback": 20, "burst_120": 1}


def copy_pins(previous):
    def pins(root):
        sources = json.loads((root / "dependencies.lock.json").read_text())["sources"]
        return {s["path"]: (s["commit"], s["url"]) for s in sources if s["kind"] == "build-dependency"}

    expected = pins(previous)
    if not expected or pins(Path.cwd()) != expected:
        raise ValueError("Build dependencies differ; do not substitute candidate sources")
    for name, (sha, _) in expected.items():
        source, dest = Path(name), previous / name
        if source.resolve().parent != Path.cwd() / "third_party" or not (source / ".git").is_dir():
            raise ValueError(f"Expected a bootstrapped build input: {name}")
        git = ["git", "-C", name]
        if subprocess.check_output([*git, "rev-parse", "HEAD"], text=True).strip() != sha:
            raise ValueError(f"Wrong revision for {name}")
        subprocess.run([*git, "diff", "--quiet", "HEAD", "--"], check=True)
        # Never copy ignored build products or a stale CMake cache into the other checkout.
        dest.mkdir(parents=True, exist_ok=False)
        subprocess.run([*git, "checkout-index", "--all", "--prefix=" + str(dest.resolve()) + "/"], check=True)


def distribution(values):
    if not values or any(type(x) is not int or x <= 0 for x in values):
        raise ValueError("Invalid or empty timing series")
    return {"n": len(values), "median_ms": round(median(values) / 1e6, 3),
            "p95_ms": round(sorted(values)[ceil(.95 * len(values)) - 1] / 1e6, 3)}


def load(path):
    data = json.loads(path.read_text())
    if data["sdk"] != 35 or data["abi"] != "x86_64" or not 1 < data["refresh_hz"] < 500:
        raise ValueError(f"Unsupported device: {path}")
    if {k: len(v) for k, v in data["samples_ns"].items()} != COUNTS:
        raise ValueError(f"Missing latency measurements: {path}")
    reopens = data["ctrl_tab_ime_reopens"]
    if type(reopens) is not int or not 0 <= reopens <= 12:
        raise ValueError("Invalid Ctrl+Tab keyboard-loss count")
    frames = data["frames_ns"]
    if set(frames) != {"typing", "ime", "switch"} or any(not rows for rows in frames.values()):
        raise ValueError(f"Missing frame timings: {path}")
    return data


def stage_report(trials, phase):
    """Separate optional timings. Zero work counts; missing work is not a zero."""
    series = {k: [] for k in STAGES}
    unavailable = {k: 0 for k in STAGES}
    if all("frame_stages_ns" not in t for t in trials):
        return None  # historical trials
    for t in trials:
        rows = t.get("frame_stages_ns", {}).get(phase)
        if not isinstance(rows, list) or len(rows) != len(t["frames_ns"][phase]):
            raise ValueError("Frame diagnostics do not match their trial")
        for row in rows:
            if not isinstance(row, list) or len(row) != len(STAGES):
                raise ValueError("Wrong number of frame stages")
            for key, ns in zip(STAGES, row):
                if type(ns) is not int:
                    raise ValueError("Non-integer frame stage")
                if ns < 0:
                    unavailable[key] += 1
                else:
                    series[key].append(ns)
    return {k: {"n": len(v), "unavailable": unavailable[k],
                "median_ms": round(median(v) / 1e6, 3) if v else None,
                "p95_ms": round(sorted(v)[ceil(.95 * len(v)) - 1] / 1e6, 3) if v else None}
            for k, v in series.items()}


def summarize(trials):
    samples = {k: distribution([n for t in trials for n in t["samples_ns"][k]]) for k in COUNTS}
    frames = {}
    for phase in ("ime", "typing", "switch"):
        records = [r for t in trials for r in t["frames_ns"][phase]]
        if any(type(d) is not int or type(lost) is not int or lost < 0 for _, d, lost in records):
            raise ValueError("Invalid Android frame metric or callback loss count")
        # The emulator can report zero or negative budgets (including whole
        # negative multiples of the display interval). Keep every duration,
        # identify these rows separately, and bound rather than invent misses.
        known = [(total, deadline) for total, deadline, _ in records if deadline > 0]
        missed = sum(total > deadline for total, deadline in known)
        unknown = len(records) - len(known)
        frames[phase] = dict(
            distribution([x[0] for x in records]),
            positive_deadlines=len(known), unclassified_deadlines=unknown,
            missed_deadlines=missed,
            missed_pct=round(100 * missed / len(known), 3) if known else None,
            missed_bounds_pct=[round(100 * n / len(records), 3) for n in (missed, missed + unknown)],
            lost_reports=sum(x[2] for x in records),
        )
        diagnostics = stage_report(trials, phase)
        if diagnostics is not None:
            frames[phase]["stages"] = diagnostics
    return {"latency": samples, "frames": frames,
            "ctrl_tab_ime_reopens": sum(t["ctrl_tab_ime_reopens"] for t in trials)}


def summary(directory, base, head):
    runs = {key: load(directory / (key + ".json")) for key in ORDER}
    if len({t["refresh_hz"] for t in runs.values()}) != 1:
        raise ValueError("Refresh rate changed during the pair")
    if len({"frame_stages_ns" in t for t in runs.values()}) != 1:
        raise ValueError("Cannot compare trials with different frame diagnostics")
    result = {"commits": {"base": base, "head": head}, "order": ORDER,
              "refresh_hz": runs[ORDER[0]]["refresh_hz"]}
    for revision in ("base", "head"):
        result[revision] = summarize([run for key, run in runs.items() if key.endswith(revision)])
        print(f"{revision}: IME reopened after Ctrl+Tab {result[revision]['ctrl_tab_ime_reopens']}/24 incl. warmups")
    for category in ("latency", "frames"):
        print(f"{category}: metric | base n median/p95 ms | head n median/p95 ms | delta median/p95 ms")
        for key, old in result["base"][category].items():
            new = result["head"][category][key]
            print(f"{key} | {old['n']} {old['median_ms']}/{old['p95_ms']} | "
                  f"{new['n']} {new['median_ms']}/{new['p95_ms']} | "
                  f"{new['median_ms'] - old['median_ms']:+.3f}/{new['p95_ms'] - old['p95_ms']:+.3f}")
            if category == "frames":
                for arm, stats in (("base", old), ("head", new)):
                    print(f"  {arm}: missed {stats['missed_deadlines']}/{stats['positive_deadlines']} "
                          f"positive deadlines, {stats['unclassified_deadlines']} unclassified; "
                          f"bounds {stats['missed_bounds_pct']}%, lost reports {stats['lost_reports']}")
    print("Debug emulator, not phone. Pixel timings include readback; deadline misses are not compositor drops.")
    (directory / "summary.json").write_text(json.dumps(result, indent=2) + "\n")


if __name__ == "__main__":
    op, path, *args = sys.argv[1:]
    if op == "pins":
        copy_pins(Path(path))
    elif op == "trial":
        print(json.dumps(summarize([load(Path(path))])))
    elif op == "summary":
        summary(Path(path), *args)
    else:
        raise SystemExit("Expected pins, trial or summary")
