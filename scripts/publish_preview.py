#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Trusted-main-only signer. Never executes downloaded scripts or checks out PR code."""
import base64
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import urllib.error
import urllib.parse
import urllib.request
import zipfile

from package_build import MAX_APK, MAX_VERSION_CODE, commit_id, positive, repo_name, sha256

MARKER = '<!-- fandroid-preview -->'
GITHUB_HOSTS = {'api.github.com', 'uploads.github.com'}
APK_NAMES = ('unsigned-preview.apk', 'bootstrap-debug.apk')
SIGNING_SETTINGS = ('ANDROID_KEYSTORE_BASE64', 'ANDROID_KEYSTORE_PASSWORD', 'ANDROID_KEY_ALIAS', 'ANDROID_KEY_PASSWORD')


def https_url(value):
    url = urllib.parse.urlsplit(value)
    if url.scheme != 'https' or not url.hostname or url.username or url.password or url.port not in (443, None) or url.fragment:
        raise ValueError('Expected an HTTPS URL without credentials')
    return url


class StripCrossHostAuth(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        old, new = https_url(req.full_url), https_url(newurl)
        if req.get_method() != 'GET':
            raise ValueError('Refusing redirect for a mutating GitHub request')
        result = super().redirect_request(req, fp, code, msg, headers, newurl)
        if result and old.netloc != new.netloc:
            result.remove_header('Authorization')
        return result


OPENER = urllib.request.build_opener(StripCrossHostAuth())


def request(url, *, data=None, method=None, binary=False):
    target = https_url(url)
    if target.hostname not in GITHUB_HOSTS:
        raise ValueError('Unsupported GitHub URL')
    headers = {
        'Authorization': 'Bearer ' + os.environ['GH_TOKEN'],
        'Accept': 'application/octet-stream' if binary and '/releases/assets/' in target.path
        else 'application/vnd.github+json',
        'X-GitHub-Api-Version': '2022-11-28',
    }
    if data is not None:
        if isinstance(data, bytes):
            headers['Content-Type'] = 'application/vnd.android.package-archive'
        else:
            data = json.dumps(data).encode('utf-8')
            headers['Content-Type'] = 'application/json'
    req = urllib.request.Request(url, data=data, method=method, headers=headers)
    limit = 210 * 1024 * 1024 if binary else 16 * 1024 * 1024
    with OPENER.open(req, timeout=60) as response:
        body = response.read(limit + 1)
    if len(body) > limit:
        raise ValueError('GitHub response exceeds size limit')
    return body if binary else (json.loads(body) if body else None)


def api(repo, suffix, **kwargs):
    return request(f'https://api.github.com/repos/{repo_name(repo)}/{suffix}', **kwargs)


def upload_asset(release, file, digest):
    url = release['upload_url'].split('{', 1)[0]
    if https_url(url).hostname != 'uploads.github.com':
        raise ValueError('Unexpected upload target')
    asset = request(url + '?name=' + urllib.parse.quote(file.name), data=file.read_bytes(), method='POST')
    if (asset.get('name') != file.name or asset.get('state') != 'uploaded' or asset.get('size') != file.stat().st_size or
            (asset.get('digest') and asset['digest'] != 'sha256:' + digest)):
        raise ValueError('GitHub did not confirm the uploaded artifact')
    return asset


def extract_artifact(data, directory):
    expected = {'build.json', *APK_NAMES}
    with zipfile.ZipFile(io.BytesIO(data)) as archive, tempfile.TemporaryDirectory(prefix='.incoming-', dir=directory) as folder:
        stage = Path(folder)
        entries = archive.infolist()
        if len(entries) != len(expected) or {i.filename for i in entries} != expected:
            raise ValueError('Unexpected artifact entries')
        if sum(i.file_size for i in entries) > MAX_APK:
            raise ValueError('Artifact too large')
        for entry in entries:
            mode = (entry.external_attr >> 16) & 0o170000
            if entry.is_dir() or mode not in (0, 0o100000) or entry.flag_bits & 1 or entry.file_size <= 0:
                raise ValueError('Unexpected artifact type')
        if archive.getinfo('build.json').file_size > 16384:
            raise ValueError('Metadata too large')
        raw_meta = archive.read('build.json')
        meta = json.loads(raw_meta)
        digests = meta.get('sha256') if isinstance(meta, dict) else None
        if not isinstance(digests, dict) or set(digests) != set(APK_NAMES):
            raise ValueError('Unexpected artifact digests')
        for name in APK_NAMES:
            digest = hashlib.sha256()
            size = 0
            with archive.open(name) as source, (stage / name).open('xb') as destination:
                for chunk in iter(lambda: source.read(1 << 20), b''):
                    size += len(chunk)
                    if size > archive.getinfo(name).file_size:
                        raise ValueError('Artifact size mismatch')
                    digest.update(chunk)
                    destination.write(chunk)
            if digest.hexdigest() != digests[name]:
                raise ValueError('Artifact digest mismatch')
        (stage / 'build.json').write_bytes(raw_meta)
        for name in (*APK_NAMES, 'build.json'):
            os.replace(stage / name, directory / name)
    return meta


def validate_run(run, repo):
    if run.get('event') != 'pull_request' or run.get('conclusion') != 'success':
        raise ValueError('Not a successful PR run')
    if (run.get('head_repository') or {}).get('full_name') != repo:
        raise ValueError('Fork signing is disabled')
    if run.get('path', '').split('@', 1)[0] != '.github/workflows/ci.yml':
        raise ValueError('Unexpected workflow')


def validate_source(run, meta, pr, repo):
    validate_run(run, repo)
    if (pr.get('head', {}).get('repo') or {}).get('full_name') != repo:
        raise ValueError('Fork signing is disabled')
    attached = {entry['number'] for entry in run.get('pull_requests', [])}
    if pr.get('state') != 'open' or pr.get('number') not in attached or pr['number'] != meta.get('pr'):
        raise ValueError('PR no longer open or unrelated')
    integers = ('schema', 'pr', 'run_id', 'run_number', 'run_attempt', 'version_code')
    if (any(type(meta.get(key)) is not int for key in integers) or meta.get('schema') != 1 or
            meta.get('repository') != repo or meta.get('run_id') != run.get('id') or
            meta.get('run_attempt') != run.get('run_attempt') or meta.get('run_number') != run.get('run_number')):
        raise ValueError('Run identity mismatch')
    commit = commit_id(meta.get('commit', ''))
    if commit != run.get('head_sha') or commit != pr['head'].get('sha'):
        raise ValueError('Stale or mismatched PR build')
    if meta.get('version_code') != 1000 + positive(run['run_number'], 'run number', maximum=MAX_VERSION_CODE - 1000):
        raise ValueError('Unexpected version code')


def sign_apk(source, destination, temp, expected_package, version_code):
    tools = Path(os.environ['ANDROID_HOME']) / 'build-tools/37.0.0'
    safe_env = {key: value for key, value in os.environ.items() if key not in (*SIGNING_SETTINGS, 'GH_TOKEN', 'GITHUB_TOKEN')}
    badging = subprocess.check_output([str(tools / 'aapt'), 'dump', 'badging', str(source)], text=True, env=safe_env)
    identity = rf"^package: name='{re.escape(expected_package)}' versionCode='{version_code}'(?:\s|$)"
    if not re.search(identity, badging, re.MULTILINE):
        raise ValueError('Unexpected APK identity/version')
    with tempfile.NamedTemporaryFile(suffix='.p12', dir=temp) as key, \
            tempfile.TemporaryDirectory(prefix='.signed-', dir=destination.parent) as staged:
        key.write(base64.b64decode(os.environ['ANDROID_KEYSTORE_BASE64'], validate=True))
        key.flush()
        apk = Path(staged) / 'signed.apk'
        signing_env = {**safe_env, **{k: os.environ[k] for k in SIGNING_SETTINGS if k.endswith('PASSWORD')}}
        subprocess.run([str(tools / 'apksigner'), 'sign', '--ks', key.name, '--ks-key-alias', os.environ['ANDROID_KEY_ALIAS'],
                        '--ks-pass', 'env:ANDROID_KEYSTORE_PASSWORD', '--key-pass', 'env:ANDROID_KEY_PASSWORD',
                        '--out', str(apk), str(source)], check=True, env=signing_env)
        subprocess.run([str(tools / 'apksigner'), 'verify', '--verbose', str(apk)], check=True, env=safe_env)
        os.replace(apk, destination)


def matching_asset(repo, release, signed, digest):
    found = [asset for asset in release['assets'] if asset['name'] == signed.name]
    if not found:
        return None
    if len(found) != 1:
        raise ValueError('Ambiguous Preview release asset')
    asset = found[0]
    if asset.get('state') == 'starter' and asset.get('size') == 0:
        # GitHub may create a zero-byte, unpublishable placeholder after failed uploads.
        api(repo, f'releases/assets/{asset["id"]}', method='DELETE')
        return None
    reported = asset.get('digest')
    if not reported:
        payload = api(repo, f'releases/assets/{asset["id"]}', binary=True)
        reported = 'sha256:' + hashlib.sha256(payload).hexdigest()
    if asset.get('state') != 'uploaded' or reported != 'sha256:' + digest:
        raise ValueError('Refusing to replace a different uploaded Preview asset')
    return asset


def post_preview_link(repo, pr_number, run, asset):
    run_id = run['id']
    url = https_url(asset['browser_download_url'])
    expected_path = f'/{repo}/releases/download/preview-pr-{pr_number}/{asset["name"]}'
    if url.hostname != 'github.com' or url.path != expected_path or url.query:
        raise ValueError('Unexpected Preview download URL')
    comment = (f'{MARKER}\n[Download Preview APK]({asset["browser_download_url"]})\n\n'
               f'Build {run["run_number"]} · source \x60{run["head_sha"][:12]}\x60 · [checks](https://github.com/{repo}/actions/runs/{run_id})\n\n'
               'Installs alongside Production, Dev and Termux. Requires the same Preview signing identity for updates.')
    page = 1
    while True:
        comments = api(repo, f'issues/{pr_number}/comments?per_page=100&page={page}')
        previous = next((c for c in comments if c['user']['login'] == 'github-actions[bot]' and c['body'].startswith(MARKER)), None)
        if previous:
            if previous['body'] != comment:
                api(repo, f'issues/comments/{previous["id"]}', data={'body': comment}, method='PATCH')
            return
        if len(comments) < 100:
            api(repo, f'issues/{pr_number}/comments', data={'body': comment}, method='POST')
            return
        page += 1


def publish(repo, run, meta, pr_number, signed, digest):
    tag = f'preview-pr-{pr_number}'
    header = f'Preview of PR #{pr_number}\n'
    body = (header + f'\nSource: \x60{meta["commit"]}\x60\nVersion code: {meta["version_code"]}\n'
            f'Build: https://github.com/{repo}/actions/runs/{run["id"]}\n\nSHA-256: \x60{digest}\x60')
    try:
        release = api(repo, f'releases/tags/{tag}')
    except urllib.error.HTTPError as error:
        if error.code != 404:
            raise
        release = api(repo, 'releases', method='POST', data={
            'tag_name': tag, 'target_commitish': meta['commit'], 'name': f'Preview PR #{pr_number}',
            'body': body, 'prerelease': True, 'make_latest': 'false',
        })
    if not release.get('prerelease') or release.get('draft') or not (release.get('body') or '').startswith(header):
        raise ValueError('Refusing to replace a release not managed by Preview')
    order = (run['run_number'], run['run_attempt'])
    previous_order = re.search(r'<!-- preview-order: (\d+):(\d+) -->', release['body'])
    old = tuple(map(int, previous_order.groups())) if previous_order else None
    if old and old > order:
        print('A newer Preview is already published.')
        return
    asset = matching_asset(repo, release, signed, digest)
    if old == order and not asset:
        raise ValueError('Published Preview asset missing; inspect the release before retrying')
    if old != order:
        if asset is None:
            asset = upload_asset(release, signed, digest)
        # Never retarget or clean up this release before the new asset safely exists.
        validate_source(run, meta, api(repo, f'pulls/{pr_number}'), repo)
        api(repo, f'git/refs/tags/{tag}', data={'sha': meta['commit'], 'force': True}, method='PATCH')
        body += f'\n\n<!-- preview-order: {order[0]}:{order[1]} -->'
        api(repo, f'releases/{release["id"]}', data={'body': body, 'prerelease': True, 'make_latest': 'false'}, method='PATCH')
    post_preview_link(repo, pr_number, run, asset)
    prefix = f'FAndroidTerminal-pr-{pr_number}-build-'
    for candidate in release['assets']:
        if candidate['id'] != asset['id'] and re.fullmatch(re.escape(prefix) + r'\d+-\d+\.apk', candidate['name']):
            api(repo, f'releases/assets/{candidate["id"]}', method='DELETE')
    print(f'Published Preview for PR #{pr_number}: {meta["commit"][:12]}')


def main():
    repo = repo_name(os.environ['GITHUB_REPOSITORY'])
    run_id = positive(os.environ['SOURCE_RUN_ID'], 'source run ID')
    run = api(repo, f'actions/runs/{run_id}')
    validate_run(run, repo)
    if run['id'] != run_id:
        raise ValueError('Run identity mismatch')
    artifacts = api(repo, f'actions/runs/{run_id}/artifacts')['artifacts']
    matching = [a for a in artifacts if a['name'] == 'android-build' and not a['expired']]
    if not matching:
        print('No APK artifact (documentation-only or expired build); nothing to publish.')
        return
    if len(matching) != 1:
        raise ValueError('Ambiguous build artifact')
    with tempfile.TemporaryDirectory(prefix='fandroid-publish-') as temporary:
        temp = Path(temporary)
        meta = extract_artifact(request(matching[0]['archive_download_url'], binary=True), temp)
        pr_number = positive(meta.get('pr'), 'PR number')
        validate_source(run, meta, api(repo, f'pulls/{pr_number}'), repo)
        signed = temp / f'FAndroidTerminal-pr-{pr_number}-build-{run["run_number"]}-{run["run_attempt"]}.apk'
        sign_apk(temp / 'unsigned-preview.apk', signed, temp, 'io.github.aqsama.fandroidterminal.preview', meta['version_code'])
        validate_source(run, meta, api(repo, f'pulls/{pr_number}'), repo)
        publish(repo, run, meta, pr_number, signed, sha256(signed))


if __name__ == '__main__':
    main()
