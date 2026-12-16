#!/usr/bin/env bash
# Builds the native PRoot guest runtime from source with the Android NDK.
#
# Usage: scripts/build-proot-runtime.sh <ndk-dir> <min-sdk> <out-dir>
#
# Inputs (no network access):
#   third_party/proot and third_party/libandroid-shmem: git pins from bootstrap.sh
#   third_party/talloc: talloc 2.4.3 core sources + generated config.h
#   patches/proot-android.patch: adaptation applied only to a temporary copy
#
# Outputs in <out-dir>:
#   libproot.so         PRoot executable, talloc and android-shmem linked statically
#   libproot_loader.so  PRoot's 64-bit loader (selected at runtime via PROOT_LOADER)
#
# The APK only exposes executables through the JNI library directory, which is
# why both binaries carry lib*.so names.
set -euo pipefail

if [ $# -ne 3 ]; then
  echo "usage: $0 <ndk-dir> <min-sdk> <out-dir>" >&2
  exit 2
fi

NDK_DIR=$1
MIN_SDK=$2
[[ $MIN_SDK =~ ^[1-9][0-9]{0,2}$ ]] || { echo 'min-sdk must be a positive Android API level' >&2; exit 2; }
OUT_DIR=$(mkdir -p -- "$3" && cd -- "$3" && pwd -P)
REPO_ROOT=$(cd -- "$(dirname -- "$0")/.." && pwd -P)
export LC_ALL=C SOURCE_DATE_EPOCH=0
NATIVE_DIR="$REPO_ROOT/third_party"
PROOT_VERSION=5.1.107.92

case "$(uname -s)" in
  Darwin) HOST_TAG=darwin-x86_64 ;;
  Linux) HOST_TAG=linux-x86_64 ;;
  *) echo "unsupported build host $(uname -s)" >&2; exit 1 ;;
esac
TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/$HOST_TAG/bin"
if [ ! -x "$TOOLCHAIN/clang" ]; then
  echo "NDK clang not found under $TOOLCHAIN" >&2
  exit 1
fi
# A unique staging directory avoids partially updated and overlapping builds.
WORK_DIR=$(mktemp -d "$OUT_DIR/.work.XXXXXXXX")
trap 'rm -rf -- "$WORK_DIR"' EXIT
mkdir -p "$WORK_DIR/include" "$WORK_DIR/lib"
for name in proot libandroid-shmem; do
  PIN=$(python3 - "$REPO_ROOT" "$name" <<'PYPIN'
from pathlib import Path
import sys
root, name = Path(sys.argv[1]), sys.argv[2]
sys.path.insert(0, str(root / 'scripts'))
from fetch_build_dependency import read_lock
print(next(source['commit'] for source in read_lock(root) if source.get('path') == f'third_party/{name}'))
PYPIN
  )
  src="$NATIVE_DIR/$name"
  if [[ ! -d "$src/.git" || $(git -C "$src" rev-parse --verify --quiet HEAD) != "$PIN" ]]; then
    echo "missing pinned $name checkout; run scripts/bootstrap.sh" >&2
    exit 1
  fi
  mkdir -p "$WORK_DIR/$name"
  # Archive the pinned revision, not local edits or generated worktree files.
  git -C "$src" archive --format=tar "$PIN" | tar -xf - -C "$WORK_DIR/$name"
done
TARGET="aarch64-linux-android$MIN_SDK"
CC=("$TOOLCHAIN/clang" "--target=$TARGET")
AR="$TOOLCHAIN/llvm-ar"
# Map both fixed repo paths and random staging paths out of the outputs.
REPO_MAP="-ffile-prefix-map=$REPO_ROOT=."
WORK_MAP="-ffile-prefix-map=$WORK_DIR=."
printf -v MAKE_CC '%q %q' "${CC[@]}"
printf -v REPRO_FLAGS '%q %q' "$REPO_MAP" "$WORK_MAP"
printf -v INCLUDE_FLAG '%q' "-I$WORK_DIR/include"
printf -v LIB_FLAG '%q' "-L$WORK_DIR/lib"

# Keep upstream pristine; apply our relocatable shmem key-path adjustment to a build copy.
cp "$WORK_DIR/libandroid-shmem/shmem.c" "$WORK_DIR/shmem.c"
python3 - "$WORK_DIR/shmem.c" <<'PYFIX'
import pathlib, sys
p = pathlib.Path(sys.argv[1])
s = p.read_text(encoding="utf-8")
old = 'sprintf(symlink_path, ASHV_KEY_SYMLINK_PATH, key);'
new = 'snprintf(symlink_path, sizeof(symlink_path), "%s/ashv_key_%d", getenv("TMPDIR") ? getenv("TMPDIR") : "/data/local/tmp", key);'
if s.count(old) != 1:
    raise SystemExit("Pinned shmem source no longer matches the Android adaptation")
p.write_text(s.replace(old, new), encoding="utf-8")
PYFIX

# talloc (LGPL-3.0-or-later) and libandroid-shmem (BSD-3-Clause) as static archives.
"${CC[@]}" -O2 -fPIC -fvisibility=hidden -D_GNU_SOURCE=1 -D__STDC_WANT_LIB_EXT1__=1 \
  "$REPO_MAP" "$WORK_MAP" \
  -I"$NATIVE_DIR/talloc" -I"$NATIVE_DIR/talloc/lib/replace" \
  -c "$NATIVE_DIR/talloc/talloc.c" -o "$WORK_DIR/talloc.o"
# Termux's patched NDK headers supply _PATH_TMP and a transitive <fcntl.h>;
# the stock NDK does neither. Key symlinks live in the app's own cache dir.
"${CC[@]}" -O2 -fPIC -std=c11 "$REPO_MAP" "$WORK_MAP" \
  -include fcntl.h -D_PATH_TMP="\"/data/local/tmp/\"" \
  -c "$WORK_DIR/shmem.c" -I"$WORK_DIR/libandroid-shmem" -o "$WORK_DIR/shmem.o"
"$AR" rcsD "$WORK_DIR/lib/libtalloc.a" "$WORK_DIR/talloc.o"
"$AR" rcsD "$WORK_DIR/lib/libandroid-shmem.a" "$WORK_DIR/shmem.o"
cp "$NATIVE_DIR/talloc/talloc.h" "$WORK_DIR/libandroid-shmem/shm.h" "$WORK_DIR/include/"

# PRoot source edits stay inside the staged archive.
(cd "$WORK_DIR/proot" && GIT_CEILING_DIRECTORIES="$WORK_DIR" git apply --recount "$REPO_ROOT/patches/proot-android.patch")

# Flags go through the environment: the GNUmakefile appends to them with +=,
# whereas command-line variables would replace its own include paths. Only
# static archives sit in the -L directory, so -ltalloc/-landroid-shmem link
# statically; liblog supplies logging and libandroid supplies API 26+ shared memory. Segments are
# 16 KB aligned so the binaries load on 16 KB page-size devices.
jobs=$(getconf _NPROCESSORS_ONLN)
if ((jobs > 8)); then jobs=8; fi
CPPFLAGS="$INCLUDE_FLAG -DARG_MAX=131072 -DVERSION=\\\"$PROOT_VERSION\\\"" \
CFLAGS="-O2 $REPRO_FLAGS" \
LDFLAGS="$LIB_FLAG -llog -landroid -Wl,--build-id=none -Wl,-z,max-page-size=16384" \
LOADER_LDFLAGS="-Wl,-z,max-page-size=16384" \
make -C "$WORK_DIR/proot/src" -j"$jobs" proot loader/loader \
  CC="$MAKE_CC" LD="$MAKE_CC" \
  STRIP="$TOOLCHAIN/llvm-strip" OBJCOPY="$TOOLCHAIN/llvm-objcopy" OBJDUMP="$TOOLCHAIN/llvm-objdump" \
  GIT=false \
  PROOT_WITH_LIBANDROID_SHMEM=true \
  PROOT_UNBUNDLE_LOADER=/proot-loader-is-set-via-PROOT_LOADER

"$TOOLCHAIN/llvm-strip" -o "$WORK_DIR/libproot.so" "$WORK_DIR/proot/src/proot"
"$TOOLCHAIN/llvm-strip" -o "$WORK_DIR/libproot_loader.so" "$WORK_DIR/proot/src/loader/loader"
chmod 755 "$WORK_DIR/libproot.so" "$WORK_DIR/libproot_loader.so"
for name in libproot.so libproot_loader.so; do
  [[ ! -d "$OUT_DIR/$name" ]] || { echo "not an output file: $OUT_DIR/$name" >&2; exit 1; }
done
for name in libproot.so libproot_loader.so; do
  mv -f -- "$WORK_DIR/$name" "$OUT_DIR/$name"
done
