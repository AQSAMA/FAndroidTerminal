#!/usr/bin/env bash
# SPDX-License-Identifier: GPL-3.0-only
# Called only inside the opt-in device job, after the normal candidate build.
set -euo pipefail
cd "$(dirname "$0")/../.."
die() { printf '%s\n' "$*" >&2; exit 1; }
[[ ${GITHUB_ACTIONS:-} == true && ${RUNNER_ENVIRONMENT:-} == github-hosted ]] ||
  die 'Paired runs require a disposable GitHub-hosted runner.'
serial=$(adb devices | awk 'NR>1 && NF { print $1 }')
[[ $serial =~ ^emulator-[0-9]+$ ]] || die 'Expected exactly one emulator and no other devices.'
device() { adb -s "$serial" "$@"; }
prop() { device shell getprop "$1" | tr -d '\r'; }
[[ $(prop ro.kernel.qemu) == 1 || $(prop ro.boot.qemu) == 1 ]] || die 'Not an emulator.'
[[ $(prop ro.build.version.sdk) == 35 && $(prop ro.product.cpu.abi) == x86_64 ]] ||
  die 'Expected API 35 x86_64.'
app=io.github.aqsama.fandroidterminal.debug
packages=$(device shell pm list packages "$app")
[[ -z $packages ]] || die 'Refusing to replace an existing installation.'
base=000253bcf89c83cb45772c82dde7eb41476d0d49
head=$(git rev-parse HEAD)
test=app/src/androidTest/java/io/github/aqsama/fandroidterminal/PairedTerminalPerformanceTest.kt
out=build/device-screenshots/paired
mkdir -p "$out"
git diff --quiet HEAD -- || die 'Expected a clean candidate checkout.'
if ! git cat-file -e "$base^{commit}" 2>/dev/null; then
  GIT_TERMINAL_PROMPT=0 git fetch --no-tags --depth=1 https://github.com/AQSAMA/FAndroidTerminal.git "$base"
fi

temp=$(mktemp -d)
previous="$temp/baseline"
owned=false
declare -A saved=()
uninstall() {
  for pkg in "$app.test" "$app"; do
    if device shell pm path "$pkg" | grep -q '^package:'; then device uninstall "$pkg"; fi
  done
}
cleanup() {
  set +e
  if $owned; then uninstall; fi
  for key in "${!saved[@]}"; do
    if [[ ${saved[$key]} == null ]]; then
      device shell settings delete "${key%:*}" "${key#*:}"
    else
      device shell settings put "${key%:*}" "${key#*:}" "${saved[$key]}"
    fi
  done
  if [[ -f $previous/.git ]]; then git worktree remove --force "$previous"; fi
  if [[ -f $temp/instrument.log ]]; then unlink "$temp/instrument.log"; fi
  rmdir "$temp"
}
trap cleanup EXIT
git worktree add --quiet --detach "$previous" "$base"
[[ $(git -C "$previous" rev-parse HEAD) == "$base" ]]
python3 tests/perf/compare.py pins "$previous"
install -m 644 -D "$test" "$previous/$test"
cmp "$test" "$previous/$test"
# The workflow has already populated Gradle caches and assembled both candidate APKs.
(cd "$previous" && ./gradlew --offline :app:assembleDebug :app:assembleDebugAndroidTest --console=plain)

for key in secure:show_ime_with_hard_keyboard global:animator_duration_scale \
           global:window_animation_scale global:transition_animation_scale; do
  saved[$key]=$(device shell settings get "${key%:*}" "${key#*:}" | tr -d '\r')
  [[ ${saved[$key]} =~ ^(null|[0-9]+([.][0-9]+)?)$ ]] || die 'Unexpected emulator setting.'
  device shell settings put "${key%:*}" "${key#*:}" 1
done
# ABBA, with the same cold app data, permissions, visible IME and APK per arm.
for trial in 1-base 2-head 3-head 4-base; do
  src=.
  if [[ $trial == *-base ]]; then src=$previous; fi
  apk="$src/app/build/outputs/apk"
  echo "Paired trial: $trial"
  owned=true
  device install -t "$apk/debug/app-debug.apk"
  device install -t "$apk/androidTest/debug/app-debug-androidTest.apk"
  device shell pm grant "$app" android.permission.POST_NOTIFICATIONS
  # The offline baseline build can outlast the display's idle timeout.
  # Only wake this empty disposable AVD. Never dismiss a lock screen or dialog.
  device shell input keyevent KEYCODE_WAKEUP
  sleep 2
  timeout 180 adb -s "$serial" shell am instrument -w -r \
    -e class io.github.aqsama.fandroidterminal.PairedTerminalPerformanceTest \
    -e pairedTerminal disposable-ci "$app.test/androidx.test.runner.AndroidJUnitRunner" |
    tee "$temp/instrument.log"
  grep -Eq 'OK \(1 test\)' "$temp/instrument.log" || die "Not measured: failed benchmark in $trial."
  device exec-out run-as "$app" cat files/paired-terminal.json > "$out/$trial.json"
  python3 tests/perf/compare.py trial "$out/$trial.json"
  # Do not disturb the interaction phase or share these observations with it.
  # This package was absent on entry and just installed on the disposable AVD.
  for attempt in 1 2 3; do
    if ! observation=$(timeout 25 adb -s "$serial" shell am start -W -S \
        -a android.intent.action.MAIN -c android.intent.category.LAUNCHER \
        -n "$app/io.github.aqsama.fandroidterminal.MainActivity" 2>/dev/null); then
      observation=''
    fi
    printf '%s\n' "$observation" | python3 tests/perf/launch_report.py >> "$out/$trial.launch"
  done
  uninstall
  owned=false
done
python3 tests/perf/compare.py summary "$out" "$base" "$head"
python3 tests/perf/launch_report.py "$out"
