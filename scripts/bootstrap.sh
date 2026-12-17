#!/usr/bin/env bash
set -euo pipefail
[[ $# == 0 ]] || { echo 'Usage: scripts/bootstrap.sh' >&2; exit 2; }
ROOT=$(cd -- "$(dirname -- "$0")/.." && pwd -P)
cd "$ROOT"
export PYTHONUTF8=1
python3 scripts/fetch_build_dependency.py
python3 scripts/check_repository.py
printf '%s\n' 'Build dependency ready. JDK 17 and Android SDK requirements: docs/development.md'
