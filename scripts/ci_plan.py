#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
import os
from pathlib import Path
import subprocess
import sys

DOCS = {'README.md', 'AGENTS.md', '.gitmodules'}


def needs_build(base, force=False):
    if force or not base:
        return True
    rev = subprocess.run(['git', 'rev-parse', '--verify', '--end-of-options', base + '^{commit}'],
                         stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
    if rev.returncode:
        return True  # No trustworthy diff: run the full checks.
    diff = subprocess.run(['git', 'diff', '--name-only', '-z', '--no-renames', rev.stdout.strip(), 'HEAD', '--'],
                          stdout=subprocess.PIPE, check=True)
    paths = (os.fsdecode(name) for name in diff.stdout.split(b'\0') if name)
    return any(not path.startswith(('docs/', 'references/')) and path not in DOCS for path in paths)


def main():
    base = sys.argv[1] if len(sys.argv) > 1 else ''
    build = needs_build(base, force=os.getenv('FORCE_APK') == 'true')
    with Path(os.environ['GITHUB_OUTPUT']).open('a', encoding='utf-8') as output:
        output.write(f'build={str(build).lower()}\n')
    print('Android build requested' if build else 'Documentation/reference-only change; Android build skipped')


if __name__ == '__main__':
    main()
