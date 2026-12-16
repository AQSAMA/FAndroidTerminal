#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Prepare exact, shallow source snapshots for the Android build."""
import json
import os
from pathlib import Path, PurePosixPath
import re
import subprocess
import tempfile
from urllib.parse import urlsplit

ROOT = Path(__file__).resolve().parents[1]


def read_lock(root):
    lock = json.loads((root / 'dependencies.lock.json').read_text(encoding='utf-8'))
    if lock.get('schema', 1) != 1 or not isinstance(lock.get('sources'), list):
        raise ValueError('Unsupported dependency lock')
    names, paths = set(), set()
    for source in lock['sources']:
        if not re.fullmatch(r'[a-zA-Z0-9_.-]+', source['name']) or source['name'] in names:
            raise ValueError('Invalid or duplicate source name')
        names.add(source['name'])
        if not re.fullmatch(r'[a-f0-9]{40}', source['commit']):
            raise ValueError(f"Invalid commit: {source['name']}")
        if source['kind'] not in {'adapted', 'build-dependency', 'browser-distribution'}:
            raise ValueError(f"Unknown dependency kind: {source['kind']}")
        url = urlsplit(source['url'])
        if url.username or url.password or url.query or url.fragment:
            raise ValueError(f"Unsupported dependency origin: {source['name']}")
        if url.scheme != 'https' or not url.hostname:
            # Ordinary build input always uses HTTPS. Hermetic tests inject a different root.
            if root.resolve() == ROOT or url.scheme != 'file' or url.netloc:
                raise ValueError(f"Unsupported dependency origin: {source['name']}")
        if source['kind'] == 'build-dependency':
            path = source['path']
            parts = PurePosixPath(path).parts
            if (len(parts) != 2 or parts[0] != 'third_party' or str(PurePosixPath(path)) != path or
                    not re.fullmatch(r'[a-zA-Z0-9][a-zA-Z0-9_.-]*', parts[1]) or path in paths):
                raise ValueError(f"Invalid or duplicate dependency path: {path}")
            paths.add(path)
    return lock['sources']


def git(*args, cwd, check=True):
    env = {name: value for name, value in os.environ.items() if not name.startswith('GIT_')}
    env.update(GIT_CONFIG_NOSYSTEM='1', GIT_CONFIG_GLOBAL=os.devnull, GIT_TERMINAL_PROMPT='0')
    result = subprocess.run(
        ['git', '-c', f'core.hooksPath={os.devnull}', '-c', 'core.autocrlf=false', *args],
        cwd=cwd, env=env, text=True, stdout=subprocess.PIPE, check=check,
    )
    return result.stdout.strip() if result.returncode == 0 else None


def checkout(source, destination):
    """Retry a previously interrupted initialization or advance a clean checkout."""
    origin = git('config', '--local', '--get', 'remote.origin.url', cwd=destination, check=False)
    if origin is None and git('rev-parse', '--verify', '--quiet', 'HEAD', cwd=destination, check=False) is None:
        if any(entry.name != '.git' for entry in destination.iterdir()):
            raise SystemExit(f'Refusing nonempty dependency directory: {destination}')
        git('remote', 'add', 'origin', source['url'], cwd=destination)
    elif origin != source['url']:
        raise SystemExit(f'Unexpected dependency origin: {destination}')
    if git('status', '--porcelain', '--untracked-files=normal', cwd=destination):
        raise SystemExit(f'Preserve local dependency edits before fetching: {destination}')
    revision = source['commit']
    if git('rev-parse', '--verify', '--quiet', 'HEAD', cwd=destination, check=False) == revision:
        return False
    git('fetch', '--no-tags', '--depth', '1', '--', source['url'], revision, cwd=destination)
    if git('rev-parse', '--verify', 'FETCH_HEAD^{commit}', cwd=destination) != revision:
        raise SystemExit(f'Dependency revision mismatch: {destination}')
    git('checkout', '--quiet', '--detach', revision, cwd=destination)
    return True


def prepare(root, source):
    destination = root / source['path']
    if destination.is_symlink() or destination.parent.is_symlink() or (destination / '.git').is_symlink():
        raise SystemExit(f'Refusing symlink checkout: {destination}')
    if (destination / '.git').is_dir():
        return checkout(source, destination)
    if destination.exists() and (not destination.is_dir() or any(destination.iterdir())):
        raise SystemExit(f'Refusing nonempty dependency directory: {destination}')
    destination.parent.mkdir(parents=True, exist_ok=True)
    # Stage new checkouts separately so a failed download cannot look like a valid pin.
    with tempfile.TemporaryDirectory(prefix='.source-', dir=destination.parent) as temporary:
        candidate = Path(temporary) / 'checkout'
        candidate.mkdir()
        git('init', '--quiet', cwd=candidate)
        checkout(source, candidate)
        try:
            candidate.rename(destination)
        except OSError:
            # A concurrent build may have installed the same pin while this one fetched it.
            if destination.is_symlink() or (destination / '.git').is_symlink() or not (destination / '.git').is_dir():
                raise
            return checkout(source, destination)
    return True


def fetch(root=ROOT):
    for source in read_lock(root):
        if source['kind'] != 'build-dependency':
            continue
        action = 'Fetched' if prepare(root, source) else 'Ready'
        print(f"{action}: {source['name']} at {source['commit']}")


if __name__ == '__main__':
    fetch()
