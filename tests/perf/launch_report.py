#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Reduce shell startup observations to numeric diagnostics; never persist shell output."""
from __future__ import annotations

from pathlib import Path
import re
import statistics
import sys

TRIALS = ("1-base", "2-head", "3-head", "4-base")
COMPONENT = "io.github.aqsama.fandroidterminal.debug/io.github.aqsama.fandroidterminal.MainActivity"


def observe(raw: str) -> int | None:
    fields: dict[str, str] = {}
    for line in raw.splitlines():
        field, separator, value = line.partition(":")
        if not separator or field not in {"Status", "LaunchState", "Activity", "TotalTime"}:
            continue
        if field in fields:
            return None
        fields[field] = value.strip()
    if fields.get("Status") != "ok" or fields.get("LaunchState") != "COLD":
        return None
    if fields.get("Activity") != COMPONENT:
        return None
    milliseconds = fields.get("TotalTime", "")
    if not re.fullmatch(r"[1-9][0-9]{0,4}", milliseconds):
        return None
    return int(milliseconds)


def report(directory: Path) -> str:
    halves: dict[str, list[int]] = {"base": [], "head": []}
    for trial in TRIALS:
        rows = (directory / (trial + ".launch")).read_text(encoding="ascii").splitlines()
        if len(rows) != 3 or any(not re.fullmatch("[1-9][0-9]{0,4}", row) for row in rows):
            return "Initial display not measured: incomplete cold-process pairs."
        halves[trial.split("-")[1]].extend(map(int, rows))
    return "Initial display, not readiness (ms): " + " | ".join(
        f"{side} n={len(values)} median={statistics.median(values):g} range={min(values)}–{max(values)}"
        for side, values in halves.items()
    )


if __name__ == "__main__":
    if len(sys.argv) == 1:
        print(observe(sys.stdin.read()) or "unavailable")
    else:
        print(report(Path(sys.argv[1])))
