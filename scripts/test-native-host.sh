#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
: "${JAVA_HOME:?Set JAVA_HOME to a JDK (17+)}"
build="$(mktemp -d)"
trap 'rm -rf "$build"' EXIT
compiler=("${CC:-cc}" -Wall -Wextra -Werror -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux")
patch -s -f -o "$build/termux.c" third_party/termux-pty/termux.c -i patches/termux-pty-lifecycle.patch
"${compiler[@]}" -shared -fPIC -D_GNU_SOURCE "$build/termux.c" -o "$build/libtermux.so"
"$JAVA_HOME/bin/javac" -d "$build" core/runtime/src/main/java/com/termux/terminal/JNI.java tests/native/PtyHostTest.java
timeout 30s "$JAVA_HOME/bin/java" -Xcheck:jni --add-opens java.base/java.io=ALL-UNNAMED \
  -Djava.library.path="$build" -cp "$build" PtyHostTest
mkdir "$build/failure"
"${compiler[@]}" -shared -fPIC -D_GNU_SOURCE "$build/termux.c" tests/native/PtyFailureHooks.c \
  -Wl,--wrap=grantpt,--wrap=fork -o "$build/failure/libtermux.so"
timeout 15s "$JAVA_HOME/bin/java" -Xcheck:jni -Djava.library.path="$build/failure" -cp "$build" PtyHostTest failed-setup
"${compiler[@]}" tests/native/ChrootPathsTest.c -o "$build/chroot-paths"
"$build/chroot-paths"
"${compiler[@]}" -pthread tests/native/ReadOnlyFilesTest.c -o "$build/read-only-files"
timeout 15s "$build/read-only-files"
