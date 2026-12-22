#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Generate offline WebView assets. No npm installation or lifecycle scripts.
Only MIT-licensed browser code is included. The Linux bundle and Alpine image are
separate, optional, verified first-use downloads from the matching release.
"""
import hashlib
import io
from pathlib import Path
import sys
import tarfile
import urllib.request

# Update these pins and UnkernelImage.kt together; exercise tests/unkernel-browser.cjs.
ARCHIVES = (
    ("unkernel/-/unkernel-0.3.0-261211-8c60aa6.tgz",
     "8171889657a74a951d824f1bc9ab8b0347b3f124aa313a3cf4f6acd64ec75a74", {
         "dist/web.mjs": "web.mjs", "dist/_chunks/core.mjs": "core.mjs",
         "LICENSE-MIT": "unkernel-license.txt", "THIRD-PARTY.md": "unkernel-notices.txt",
     }),
    ("@xterm/xterm/-/xterm-6.0.0.tgz",
     "908e66e04af6c8dc6b00dd3b54de088e2e81e5ed866284fd6c2fb3c2d1c7a3f6", {
         "lib/xterm.mjs": "xterm.mjs", "css/xterm.css": "xterm.css", "LICENSE": "xterm-license.txt",
     }),
    ("@xterm/addon-fit/-/addon-fit-0.11.0.tgz",
     "26003b4517a132b64e4ff228fd88a5fda3fff5e606c76093f6dcff772e9ecec0", {
         "lib/addon-fit.mjs": "addon-fit.mjs", "LICENSE": "fit-license.txt",
     }),
)


def prepare(out: Path) -> None:
    for package, digest, members in ARCHIVES:
        with urllib.request.urlopen("https://registry.npmjs.org/" + package, timeout=90) as response:
            body = response.read(10 * 1024 * 1024)
        if hashlib.sha256(body).hexdigest() != digest:
            raise ValueError(f"SHA-256 mismatch for {package}")
        with tarfile.open(mode="r:gz", fileobj=io.BytesIO(body)) as source:
            for filename, local in members.items():
                entry = source.getmember("package/" + filename)
                if not entry.isfile() or entry.size > 8 * 1024 * 1024:
                    raise ValueError(f"Invalid file in {package}: {filename}")
                target = out / "unkernel" / local
                target.parent.mkdir(parents=True, exist_ok=True)
                data = source.extractfile(entry).read()
                if local == "web.mjs":
                    # Android ignores asset directories starting with an underscore.
                    assert data.count(b"./_chunks/core.mjs") == 1
                    data = data.replace(b"./_chunks/core.mjs", b"./core.mjs")
                target.write_bytes(data)
        print("Verified", package)


if __name__ == "__main__":
    prepare(Path(sys.argv[1]))
