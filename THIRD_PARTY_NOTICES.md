# Third-party notices

Original FAndroidTerminal code: GPL-3.0-only; see LICENSE.

## Termux PTY

Source: https://github.com/termux/termux-app/tree/8629e632fcb95da272221be327db653fb24befe9
Files: terminal-emulator/src/main/jni/termux.c and src/main/java/com/termux/terminal/JNI.java.
The Termux repository declares GPLv3-only with Apache-2.0 exceptions for Android Terminal
Emulator code in terminal-emulator/terminal-view. Original repository notice is preserved in
third_party/termux-pty/UPSTREAM-LICENSE.md; GPL and Apache texts are distributed here.
Changes on 2026-10-18: make JNI class public for the adapter; retry interrupted waitpid and
return a defined failure status. Native symbols and PTY construction are otherwise retained.
See third_party/termux-pty/README.md and patches/termux-pty.patch.
The build also applies patches/termux-pty-lifecycle.patch to an isolated copy.
The local adaptation closes descriptors on failed startup, reports invalid working
directories and rejects NULs while converting Java strings to standard UTF-8.
The pinned source and native ABI are retained.

## ConnectBot Terminal source snapshot

Copyright 2025 Kenny Root and contributors. Apache License 2.0. Includes libvterm by Paul
Evans, MIT license. Unmodified fetched source dependency; source revision
7805c30f897ecf09b6b3bb5b37d92d062253ac82. Dependency notice and source headers
are retained in the upstream source. See licenses/Apache-2.0.txt and licenses/libvterm-MIT.txt.

## June

Source: https://github.com/DenserMeerkat/June/tree/f7501172211624bdfdc2690a8c6794d2483bfafb
GPLv3. JuneConnectedList.kt and JuneFloatingActionBar.kt adapted into ConnectedGroup.kt.

Additional source: https://github.com/DenserMeerkat/June/tree/aac069dcc86c903f8984beed2f885d46d1836607
ColorSwatch.kt and PaletteCard.kt adapted into app ThemeSwatches.kt. Changes: local resources,
48 dp touch targets, selection semantics, removal of unused media palette swatch.
The app-specific theme editor and tonal color roles are original code.
Changes: app package/names, reduced parameter surface, application-specific shapes/colors.
The existing copyright holders retain their rights; this attribution does not claim authorship.

## Android, Kotlin and libraries

AndroidX/Compose and Material Components: Apache-2.0. Kotlin and kotlinx.coroutines:
Apache-2.0. Gradle Wrapper: Apache-2.0. These are pinned build/runtime dependencies, not
relicensed as exclusive app-owned code. Their notices remain in distributed dependencies.

## Linux runtime and installer

PRoot: https://github.com/termux/proot at 7266fb3e8516535682f5a9c8f3a7e70f6506eddb,
GPL-2.0-or-later (compatible with this GPLv3 application); see licenses/proot-COPYING.txt.
libandroid-shmem: https://github.com/termux/libandroid-shmem at
7f0bd7e25dbdd146265aff7c6a890029e374622d, BSD; see licenses/libandroid-shmem.txt.
Both are fetched at pinned revisions and compiled from source, never downloaded as runtime executables.

Horus: https://github.com/scarif-labs/horus at 02d6fdd495c3d1959054ac4f9200a7fe5ce6edaa,
Copyright (c) 2026 0x1379, MIT; see licenses/Horus-MIT.txt.
Adapted SafeTarExtractor, TarFixture, extractor tests, native build script and Android PRoot
patch. Changes: app package/API, cooperative cancellation, tar checksum/truncation checks,
hardlink byte budget/modes, symlink-safe deletion, build paths, relocatable shmem temp path.
Talloc 2.4.3 core/config from Horus native/talloc retains its original Samba copyrights and
LGPL-3.0-or-later license in third_party/talloc and licenses/talloc-LGPL-3.0.txt.
PRoot's GPL source patch is patches/proot-android.patch. Native binaries are 16 KiB aligned.
XZ for Java 1.10: https://tukaani.org/xz/java.html, 0BSD.

Debian rootfs is downloaded separately, not bundled in the APK. Image provenance and
hashes: docs/phone-acceptance.md. Debian packages retain their own /usr/share/doc/*/copyright
and source repository rights. No Haven or Yetty code is incorporated.

## Terax Default palette

Palette data from crynta/terax-ai, Apache License 2.0, source revision
f7bee29d8690aa0afe37ed8b4c94daeb5b0211ad, src/styles/globals.css.
Source: https://github.com/crynta/terax-ai/tree/f7bee29d8690aa0afe37ed8b4c94daeb5b0211ad
Neutral light/dark surface, foreground and ANSI colors are mapped into the original
Kotlin Material theme and terminal adapter. Surface interpolation, native shapes and
layout are host changes; no React components, fonts or artwork are included.
See licenses/Apache-2.0.txt.

## MaterialKolor

Version 4.1.1, the same palette engine version inspected in June.
Source: https://github.com/jordond/MaterialKolor/tree/4.1.1
MIT, Copyright (c) 2025 Jordon de Hoog. See licenses/MaterialKolor-MIT.txt.
Used as a pinned Maven dependency for Material color roles and palette styles.

## Terminal fonts

JetBrains Mono, IBM Plex Mono and Fira Code, SIL Open Font License 1.1, taken unmodified
from google/fonts revision 6e4b84c976cadb3c49a40fd9a1c203e4f7fcf2da (ofl/jetbrainsmono,
ofl/ibmplexmono, ofl/firacode) and bundled as core/terminal font resources.
See licenses/OFL-1.1-JetBrainsMono.txt, licenses/OFL-1.1-IBMPlexMono.txt and
licenses/OFL-1.1-FiraCode.txt.

## Terminal color schemes

Dracula, Nord, Gruvbox, Tokyo Night, Catppuccin Mocha, One Dark, Solarized and GitHub Light
are included only as their published color values (16 ANSI colors plus foreground and
background) in core/terminal TerminalSchemes.kt; no code or artwork from those projects.

## Embedded Linux VM

unkernel browser SDK 0.3.0-261211-8c60aa6 by Pooya Parsa, MIT.
Source: https://github.com/pithings/unkernel/tree/8c60aa603a3e57e385b2abc7217702faf9a6cf81
The web module import is relocated for Android asset packaging. The matching Linux kernel
bundle (Linux GPL-2.0, unkernel GPL-2.0-or-later) and Alpine distro (individual package
licenses) are optional first-use downloads from the upstream release, not included in the APK.
Upstream sources and build instructions: https://github.com/pithings/unkernel/tree/v0.3.0-261211-8c60aa6
See also /usr/share/licenses/unkernel in the guest.

xterm.js 6.0.0 and Fit addon 0.11.0, MIT, by the xterm.js authors and contributors.
Source: https://github.com/xtermjs/xterm.js/tree/f447274f430fd22513f6adbf9862d19524471c04
The browser SDK and terminal license texts and unkernel third-party notices are bundled in
the APK under assets/unkernel/ and shown under Linux VM > Open source licenses.
