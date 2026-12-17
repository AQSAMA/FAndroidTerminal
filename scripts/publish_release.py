#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Verify one Production CI artifact, sign it, and optionally publish a new release."""
import json
import os
from pathlib import Path
import re
import sys
import tempfile
import urllib.error

from package_build import MAX_APK, MAX_VERSION_CODE, commit_id, metadata_text, positive, repo_name, sha256, version_name
from publish_preview import SIGNING_SETTINGS, api, sign_apk, upload_asset


def verify_artifact(folder, expected):
    manifest = folder / 'release.json'
    source = folder / 'production-unsigned.apk'
    if (manifest.is_symlink() or source.is_symlink() or not manifest.is_file() or not source.is_file() or
            not 0 < manifest.stat().st_size <= 16384 or not 0 < source.stat().st_size <= MAX_APK):
        raise ValueError('Invalid Production artifact')
    actual = json.loads(manifest.read_text(encoding='utf-8'))
    if actual != {**expected, 'sha256': sha256(source)}:
        raise ValueError('Production artifact identity mismatch')
    return source


def verify_release_order(repo, tag, version_code):
    try:
        api(repo, 'releases/tags/' + tag)
    except urllib.error.HTTPError as error:
        if error.code != 404:
            raise
    else:
        raise ValueError('Refusing to overwrite an existing Production release')
    page = 1
    while True:
        releases = api(repo, f'releases?per_page=100&page={page}')
        for release in releases:
            if release.get('tag_name') == tag:
                raise ValueError('A release or draft already uses this Production tag')
            if release['prerelease'] or release['draft']:
                continue
            match = re.search(r'<!-- version-code: (\d+) -->', release.get('body') or '')
            if not match:
                raise ValueError('Existing Production release has no version-code record; inspect it before publishing')
            if int(match.group(1)) >= version_code:
                raise ValueError('Production version code would not increase')
        if len(releases) < 100:
            return
        page += 1


def publish(repo, signed, metadata):
    version = metadata['version_name']
    code = metadata['version_code']
    tag = 'v' + version
    verify_release_order(repo, tag, code)
    body = f'Source: \x60{metadata["commit"]}\x60\n\nSHA-256: \x60{metadata["sha256"]}\x60\n\n<!-- version-code: {code} -->'
    release = api(repo, 'releases', method='POST', data={
        'tag_name': tag, 'target_commitish': metadata['commit'], 'name': version,
        'body': body, 'draft': True, 'prerelease': False,
    })
    upload_asset(release, signed, metadata['sha256'])
    api(repo, f'releases/{release["id"]}', data={'draft': False}, method='PATCH')
    print('Production release published:', tag)


def main():
    if len(sys.argv) != 2:
        raise SystemExit('Usage: scripts/publish_release.py <unsigned-artifact-directory>')
    repo = repo_name(os.environ['GITHUB_REPOSITORY'])
    metadata = {
        'repository': repo, 'run_id': positive(os.environ['GITHUB_RUN_ID'], 'run id'),
        'commit': commit_id(os.environ['GITHUB_SHA']),
        'version_code': positive(os.environ['VERSION_CODE'], 'version code', maximum=MAX_VERSION_CODE),
        'version_name': version_name(os.environ['VERSION_NAME']),
    }
    source = verify_artifact(Path(sys.argv[1]), metadata)
    for name in SIGNING_SETTINGS:
        if not os.getenv(name):
            raise SystemExit(f'Missing Production signing configuration: {name}; see docs/github-setup.md')
    out = Path('dist')
    if out.is_symlink():
        raise ValueError('Refusing symlink artifact output')
    out.mkdir(exist_ok=True)
    signed = out / f'FAndroidTerminal-{metadata["version_name"]}.apk'
    with tempfile.TemporaryDirectory(prefix='fandroid-production-') as temp:
        sign_apk(source, signed, Path(temp), 'io.github.aqsama.fandroidterminal', metadata['version_code'])
    metadata['sha256'] = sha256(signed)
    with tempfile.TemporaryDirectory(prefix='.metadata-', dir=out) as staged:
        result = Path(staged) / 'release.json'
        result.write_text(metadata_text(metadata), encoding='utf-8')
        os.replace(result, out / 'release.json')
    if os.environ.get('PUBLISH_RELEASE') == 'true':
        publish(repo, signed, metadata)
    else:
        print('Signed artifact only; no Production release published.')


if __name__ == '__main__':
    main()
