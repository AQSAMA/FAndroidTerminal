#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Stage build APKs and publish their digest metadata last."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
MAX_APK = 200 * 1024 * 1024
MAX_VERSION_CODE = 2_100_000_000


def repo_name(value):
    if not re.fullmatch(r'[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+', value) or any(s in {'.', '..'} for s in value.split('/')):
        raise ValueError('Invalid repository')
    return value


def positive(raw, label, minimum=1, maximum=2**63-1):
    if isinstance(raw, bool) or not re.fullmatch(r'[0-9]{1,19}', str(raw)):
        raise ValueError(f'Invalid {label}')
    value = int(raw)
    if not minimum <= value <= maximum:
        raise ValueError(f'Invalid {label}')
    return value


def version_name(value):
    if len(value) > 100 or not re.fullmatch(r'[0-9]+\.[0-9]+\.[0-9]+(?:-[A-Za-z0-9.-]+)?', value):
        raise ValueError('Invalid version')
    return value


def commit_id(value):
    if not re.fullmatch(r'[a-f0-9]{40}', value):
        raise ValueError('Invalid commit')
    return value


def revision(root):
    commit = commit_id(subprocess.check_output(['git', 'rev-parse', '--verify', 'HEAD'], cwd=root, text=True).strip())
    if os.getenv('BUILD_COMMIT') and os.environ['BUILD_COMMIT'] != commit:
        raise ValueError('BUILD_COMMIT does not match the source checkout')
    return commit


def sha256(path):
    with path.open('rb') as source:
        digest = hashlib.sha256()
        for chunk in iter(lambda: source.read(1 << 20), b''):
            digest.update(chunk)
        return digest.hexdigest()


def metadata_text(meta):
    return json.dumps(meta, indent=2) + '\n'


def stage_apks(root, inputs, metadata_name, metadata, single=False):
    out = root / 'dist'
    if out.is_symlink():
        raise ValueError('Refusing symlink artifact output')
    with tempfile.TemporaryDirectory(prefix='.apk-stage-', dir=root) as directory:
        stage = Path(directory)
        digests, total = {}, 0
        for name, relative in inputs.items():
            source = root / relative
            if not source.is_file():
                raise ValueError(f'Missing APK: {relative}')
            digest, size = hashlib.sha256(), 0
            with source.open('rb') as original, (stage / name).open('xb') as target:
                for chunk in iter(lambda: original.read(1 << 20), b''):
                    size += len(chunk)
                    total += len(chunk)
                    if total > MAX_APK - 16384:
                        raise ValueError('APK artifact bundle too large')
                    digest.update(chunk)
                    target.write(chunk)
            if size == 0:
                raise ValueError(f'Empty APK: {relative}')
            digests[name] = digest.hexdigest()
        metadata['sha256'] = next(iter(digests.values())) if single else digests
        (stage / metadata_name).write_text(metadata_text(metadata), encoding='utf-8')
        out.mkdir(exist_ok=True)
        for name in (*inputs, metadata_name):
            os.replace(stage / name, out / name)


def main():
    run_number = positive(os.environ['GITHUB_RUN_NUMBER'], 'run number', maximum=MAX_VERSION_CODE - 1000)
    metadata = {
        'schema': 1, 'repository': repo_name(os.environ['GITHUB_REPOSITORY']),
        'run_id': positive(os.environ['GITHUB_RUN_ID'], 'run id'),
        'run_attempt': positive(os.environ['GITHUB_RUN_ATTEMPT'], 'run attempt'),
        'run_number': run_number, 'pr': positive(os.getenv('BUILD_PR') or '0', 'PR', minimum=0, maximum=9_999_999_999),
        'commit': revision(ROOT), 'version_code': 1000 + run_number,
    }
    stage_apks(ROOT, {
        'unsigned-preview.apk': 'app/build/outputs/apk/preview/app-preview-unsigned.apk',
        'bootstrap-debug.apk': 'app/build/outputs/apk/debug/app-debug.apk',
    }, 'build.json', metadata)


if __name__ == '__main__':
    main()
