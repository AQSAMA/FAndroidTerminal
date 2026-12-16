#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Check the rebuild inventory against the exact main tree and candidate index.

Use a full clone with the base object available. Run after staging related changes;
an unstaged edit cannot silently count as delivered work.
"""
from collections import Counter
import csv
from pathlib import Path
import subprocess

BASE = "000253bcf89c83cb45772c82dde7eb41476d0d49"
ROOT = Path(__file__).resolve().parents[1]
PRESERVE = {"protected", "license", "generated", "historical", "upstream"}
CHANGED = {"provenance", "redesigned", "restructured", "refactored", "integrated",
           "test-rework", "test-extension", "consolidated"}


def git(*args: str) -> list[str]:
    return subprocess.check_output(["git", *args], cwd=ROOT, text=True).splitlines()


def main() -> None:
    base = {line.split("\t")[1]: line.split()[2] for line in git("ls-tree", "-r", BASE)}
    candidate = {line.split("\t")[1]: line.split()[1] for line in git("ls-files", "--stage")}
    rows = csv.DictReader(git("show", ":docs/rebuild-coverage.tsv"), delimiter="\t")
    remaining = set(base)
    counts = Counter()
    problems = []
    for row in rows:
        name, disposition = row["base_path"], row["disposition"]
        replacement = row["replacement_path"]
        if name not in remaining:
            problems.append(f"{name}: duplicate or not in baseline")
            continue
        remaining.remove(name)
        if row["base_blob"] != base[name]:
            problems.append(f"{name}: wrong base blob")
        if not row["rationale"].strip() or disposition not in PRESERVE | CHANGED:
            problems.append(f"{name}: missing rationale or unsupported disposition")
        if replacement not in candidate:
            problems.append(f"{name}: missing indexed replacement {replacement}")
        elif disposition in PRESERVE:
            if replacement != name or candidate[replacement] != base[name]:
                problems.append(f"{name}: claimed preserved but changed")
        elif candidate[replacement] == base[name]:
            problems.append(f"{name}: unchanged blob mislabeled as modified")
        if (name != replacement) != (disposition == "consolidated"):
            problems.append(f"{name}: unexpected replacement mapping")
        if row["related_paths"] != "-":
            for related in row["related_paths"].split(";"):
                if related not in candidate:
                    problems.append(f"{name}: missing supporting file {related}")
        counts[disposition] += 1
    problems.extend(f"{name}: not accounted for" for name in sorted(remaining))
    if problems:
        raise SystemExit("\n".join(problems))
    print(f"{len(base)} baseline paths covered; {len(set(candidate) - set(base))} additions")
    print("  ".join(f"{label}: {counts[label]}" for label in sorted(counts)))


if __name__ == "__main__":
    main()
