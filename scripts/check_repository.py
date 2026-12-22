#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Fast source, pin and notice checks; does not compile Android."""
import ast
import os
from pathlib import Path
import re
import subprocess

from fetch_build_dependency import read_lock

ROOT = Path(__file__).resolve().parents[1]
SNAPSHOTS = ('references/', 'third_party/termlib/', 'third_party/proot/', 'third_party/libandroid-shmem/')
TEXT_EXTENSIONS = {'.kt', '.kts', '.java', '.c', '.py', '.sh', '.md', '.yml', '.toml', '.json', '.xml', '.mjs', '.cjs', '.html', '.css'}
PRIVATE_EXTENSIONS = {'.jks', '.keystore', '.p12', '.apk'}


def git_list(root, *args):
    return [os.fsdecode(record) for record in subprocess.check_output(['git', 'ls-files', '-z', *args], cwd=root).split(b'\0') if record]


def local_file(root, name):
    path = root / name
    return not path.is_symlink() and path.resolve().is_relative_to(root.resolve()) and path.is_file()


def audit(root):
    errors = []
    sources = read_lock(root)
    entries = [record.split('\t', 1) for record in git_list(root, '--stage')]
    if any(header.startswith('160000 ') for header, _ in entries):
        errors.append('Tracked source submodules remain')
    if any(name.startswith(SNAPSHOTS) for _, name in entries):
        errors.append('Local source checkouts must remain untracked')
    for item in sources:
        if item['kind'] != 'build-dependency':
            if not all(local_file(root, name) for name in item['files']):
                errors.append(f"Adapted source missing: {item['name']}")
            continue
        checkout = root / item['path']
        if checkout.is_symlink() or checkout.parent.is_symlink() or (checkout / '.git').is_symlink():
            errors.append(f"Unsafe source checkout path: {item['path']}")
        elif (checkout / '.git').is_dir():
            actual = subprocess.run(['git', '-C', str(checkout), 'rev-parse', '--verify', 'HEAD'],
                                    text=True, capture_output=True)
            if actual.returncode or actual.stdout.strip() != item['commit']:
                errors.append(f"Checkout revision mismatch: {item['path']}")
    for directory in SNAPSHOTS:
        if subprocess.run(['git', 'check-ignore', '-q', '--', directory], cwd=root).returncode:
            errors.append(f'Source directory is not ignored: {directory}')
    for name in sorted(set(git_list(root, '-co', '--exclude-standard'))):
        path = root / name
        if name.startswith('references/'):
            continue
        if path.suffix.lower() in PRIVATE_EXTENSIONS and (path.exists() or path.is_symlink()):
            errors.append(f'Forbidden generated/private file: {name}')
        if not local_file(root, name) or path.suffix not in TEXT_EXTENSIONS:
            continue
        text = path.read_text(encoding='utf-8')
        if text and not text.endswith('\n'):
            errors.append(f'Missing final newline: {name}')
        if any(line.rstrip() != line for line in text.splitlines()):
            errors.append(f'Trailing whitespace: {name}')
        if path.suffix == '.py':
            try:
                ast.parse(text, filename=name)
            except SyntaxError as error:
                errors.append(f'{name}:{error.lineno}: {error.msg}')
        if path.suffix == '.sh':
            if subprocess.run(['bash', '-n', str(path)], cwd=root).returncode:
                errors.append(f'Invalid shell syntax: {name}')
    for path in sorted((root / '.github/workflows').glob('*.yml')):
        text = path.read_text(encoding='utf-8')
        for action in re.findall(r'^\s*(?:-\s+)?uses:\s*([^\s#]+)', text, re.MULTILINE):
            if not action.startswith('./') and not re.search(r'@[a-f0-9]{40}$', action.strip('\'"')):
                errors.append(f'Unpinned action in {path.name}: {action}')
        if 'pull_request_target' in text and (path.name != 'preview-cleanup.yml' or 'checkout@' in text):
            errors.append(f'Unsafe privileged PR trigger: {path.name}')
    notices = (root / 'THIRD_PARTY_NOTICES.md').read_text(encoding='utf-8')
    asset = (root / 'app/src/main/assets/open-source-notices.txt').read_text(encoding='utf-8')
    if not asset.startswith(notices):
        errors.append('App notice asset is stale')
    return sources, errors


def check():
    sources, errors = audit(ROOT)
    if errors:
        raise SystemExit('\n'.join(errors))
    print(f'PASS: {len(sources)} source pins, hygiene, scripts, Actions pins and notices')


if __name__ == '__main__':
    check()
