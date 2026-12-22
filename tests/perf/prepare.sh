#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Called only inside the opt-in device job, before starting the disposable AVD.
set -euo pipefail
cd "$(dirname "$0")/../.."
die() { printf '%s\n' "$*" >&2; exit 1; }
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted ]] ||
  die 'Paired runs require a disposable GitHub-hosted runner.'
base=000253bcf89c83cb45772c82dde7eb41476d0d49
head=$(git rev-parse HEAD)
test=app/src/androidTest/java/io/github/aqsama/fandroidterminal/PairedTerminalPerformanceTest.kt
[[ ${GITHUB_RUN_ID:-} =~ ^[0-9]+$ && ${GITHUB_RUN_ATTEMPT:-} =~ ^[0-9]+$ ]] ||
  die 'Expected a single hosted run identity.'
[[ -d ${RUNNER_TEMP:-} && $RUNNER_TEMP == /* ]] || die 'Runner staging directory unavailable.'
pair="$RUNNER_TEMP/paired-terminal-$GITHUB_RUN_ID-$GITHUB_RUN_ATTEMPT"
git diff --quiet HEAD -- || die 'Expected a clean candidate checkout.'
umask 077
mkdir "$pair"
previous="$pair/baseline"
cleanup() {
  if [[ -f $previous/.git ]]; then git worktree remove --force "$previous"; fi
}
trap cleanup EXIT
if ! git cat-file -e "$base^{commit}" 2>/dev/null; then
  GIT_TERMINAL_PROMPT=0 git fetch --no-tags --depth=1 https://github.com/AQSAMA/FAndroidTerminal.git "$base"
fi

./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :core:runtime:assembleDebugAndroidTest --console=plain
git worktree add --quiet --detach "$previous" "$base"
[[ $(git -C "$previous" rev-parse HEAD) == "$base" ]]
python3 tests/perf/compare.py pins "$previous"
install -m 644 -D "$test" "$previous/$test"
cmp "$test" "$previous/$test"
# The workflow has already populated Gradle caches and assembled both candidate APKs.
(cd "$previous" && ./gradlew --offline :app:assembleDebug :app:assembleDebugAndroidTest --console=plain)

# Retain exactly four temporary Debug inputs outside the checkout and the
# report directory. No APK from a separate job, release or cache is consumed.
pack() {
  local side=$1 folder=$2 expected=io.github.aqsama.fandroidterminal.debug
  install -m 600 "$folder/app/build/outputs/apk/debug/app-debug.apk" "$pair/$side.apk"
  install -m 600 "$folder/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk" "$pair/$side-test.apk"
  local name aapt="$ANDROID_HOME/build-tools/37.0.0/aapt"
  name=$("$aapt" dump badging "$pair/$side.apk" | awk -F"'" '/^package:/ {print $2}')
  [[ $name == "$expected" ]] || die 'Unexpected Debug target identity.'
  name=$("$aapt" dump badging "$pair/$side-test.apk" | awk -F"'" '/^package:/ {print $2}')
  [[ $name == "$expected.test" ]] || die 'Unexpected Debug test identity.'
}
pack head .
pack base "$previous"
printf '%s\n' "$base" "$head" > "$pair/revisions"
(cd "$pair" && sha256sum base.apk base-test.apk head.apk head-test.apk > SHA256SUMS)
