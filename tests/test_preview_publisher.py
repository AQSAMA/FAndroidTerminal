# SPDX-License-Identifier: GPL-3.0-only
from contextlib import redirect_stdout
import hashlib
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch
import urllib.error
import urllib.request
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / 'scripts'))
import publish_preview as preview
import publish_release as production


class PreviewPublisherTest(unittest.TestCase):
    def fixtures(self):
        sha = 'a' * 40
        run = {
            'id': 10, 'run_attempt': 1, 'run_number': 3, 'event': 'pull_request', 'conclusion': 'success',
            'path': '.github/workflows/ci.yml', 'head_repository': {'full_name': 'owner/repo'},
            'head_sha': sha, 'pull_requests': [{'number': 2}],
        }
        meta = {
            'schema': 1, 'repository': 'owner/repo', 'run_id': 10, 'run_attempt': 1, 'run_number': 3,
            'pr': 2, 'commit': sha, 'version_code': 1003,
        }
        pr = {'number': 2, 'state': 'open', 'head': {'sha': sha, 'repo': {'full_name': 'owner/repo'}}}
        return run, meta, pr

    def test_only_current_same_repository_pr_can_be_signed(self):
        run, meta, pr = self.fixtures()
        preview.validate_source(run, meta, pr, 'owner/repo')
        for change in [('head', {'sha': 'b'*40, 'repo': {'full_name': 'owner/repo'}}), ('state', 'closed')]:
            with self.assertRaises(ValueError):
                preview.validate_source(run, meta, {**pr, change[0]: change[1]}, 'owner/repo')
        for change in [('schema', True), ('version_code', 1), ('run_number', 2), ('pr', 999), ('run_attempt', 2)]:
            with self.assertRaises(ValueError):
                preview.validate_source(run, {**meta, change[0]: change[1]}, pr, 'owner/repo')
        for change in [('head_repository', {'full_name': 'other/fork'}), ('path', '.github/workflows/other.yml')]:
            with self.assertRaises(ValueError):
                preview.validate_source({**run, change[0]: change[1]}, meta, pr, 'owner/repo')

    def archive(self, extra=None, corrupt=False, symlink=False):
        result = io.BytesIO()
        data = {'unsigned-preview.apk': b'preview', 'bootstrap-debug.apk': b'debug'}
        meta = {'sha256': {name: hashlib.sha256(value).hexdigest() for name, value in data.items()}}
        if corrupt:
            meta['sha256']['unsigned-preview.apk'] = '0'*64
        with zipfile.ZipFile(result, 'w') as archive:
            for name, value in data.items():
                entry = zipfile.ZipInfo(name)
                if symlink:
                    entry.create_system = 3
                    entry.external_attr = 0o120777 << 16
                archive.writestr(entry, value)
            archive.writestr('build.json', json.dumps(meta))
            if extra:
                archive.writestr(extra, b'extra')
        return result.getvalue()

    def test_bad_inputs_never_replace_verified_artifact_files(self):
        with tempfile.TemporaryDirectory() as folder:
            dest = Path(folder)
            preview.extract_artifact(self.archive(), dest)
            for payload in [self.archive('../escape'), self.archive('scripts/run.sh'),
                            self.archive(corrupt=True), self.archive(symlink=True)]:
                with self.assertRaises(ValueError):
                    preview.extract_artifact(payload, dest)
                self.assertEqual((dest / 'unsigned-preview.apk').read_bytes(), b'preview')
                self.assertEqual(sorted(p.name for p in dest.iterdir()),
                                 ['bootstrap-debug.apk', 'build.json', 'unsigned-preview.apk'])

    def test_redirect_drops_authorization_and_refuses_http_and_mutations(self):
        handler = preview.StripCrossHostAuth()
        req = urllib.request.Request('https://api.github.com/artifact', headers={'Authorization': 'Bearer fixture'})
        redirected = handler.redirect_request(req, None, 302, 'Found', {}, 'https://objects.githubusercontent.com/file')
        self.assertIsNone(redirected.get_header('Authorization'))
        same_host = handler.redirect_request(req, None, 302, 'Found', {}, 'https://api.github.com/next')
        self.assertEqual('Bearer fixture', same_host.get_header('Authorization'))
        for target in ['http://api.github.com/next', 'https://someone@objects.githubusercontent.com/file']:
            with self.assertRaises(ValueError):
                handler.redirect_request(req, None, 302, 'Found', {}, target)
        mutating = urllib.request.Request('https://uploads.github.com/artifact', method='POST')
        with self.assertRaises(ValueError):
            handler.redirect_request(mutating, None, 302, 'Found', {}, 'https://uploads.github.com/other')

    def test_upload_is_confirmed_and_bound_to_github(self):
        with tempfile.TemporaryDirectory() as folder:
            apk = Path(folder) / 'fixture.apk'
            apk.write_bytes(b'fixture')
            digest = hashlib.sha256(b'fixture').hexdigest()
            release = {'upload_url': 'https://uploads.github.com/repos/owner/repo/releases/55/assets{?name,label}'}
            expected = {'name': apk.name, 'state': 'uploaded', 'size': 7, 'digest': 'sha256:' + digest}
            with patch.object(preview, 'request', return_value=expected) as request:
                self.assertEqual(preview.upload_asset(release, apk, digest), expected)
                request.assert_called_once_with(
                    'https://uploads.github.com/repos/owner/repo/releases/55/assets?name=fixture.apk',
                    data=b'fixture', method='POST')
            for change in [('size', 6), ('state', 'starter'), ('digest', 'sha256:' + '0'*64)]:
                with patch.object(preview, 'request', return_value={**expected, change[0]: change[1]}):
                    with self.assertRaisesRegex(ValueError, 'did not confirm'):
                        preview.upload_asset(release, apk, digest)
            with patch.object(preview, 'request') as request:
                with self.assertRaisesRegex(ValueError, 'upload target'):
                    preview.upload_asset({'upload_url': 'https://api.github.com/elsewhere'}, apk, digest)
                request.assert_not_called()

    def test_reuse_only_an_identical_asset_or_a_known_interrupted_placeholder(self):
        apk = Path('fixture.apk')
        digest = 'b'*64
        good = {'id': 5, 'name': apk.name, 'state': 'uploaded', 'digest': 'sha256:' + digest}
        with patch.object(preview, 'api') as api:
            self.assertEqual(preview.matching_asset('owner/repo', {'assets': [good]}, apk, digest), good)
            with self.assertRaisesRegex(ValueError, 'Refusing'):
                preview.matching_asset('owner/repo', {'assets': [{**good, 'digest': 'sha256:' + '0'*64}]}, apk, digest)
            api.assert_not_called()
            self.assertIsNone(preview.matching_asset(
                'owner/repo', {'assets': [{**good, 'state': 'starter', 'size': 0}]}, apk, digest))
            api.assert_called_once_with('owner/repo', 'releases/assets/5', method='DELETE')

    def test_failed_upload_does_not_move_the_preview_tag_or_remove_prior_asset(self):
        run, meta, _ = self.fixtures()
        release = {
            'id': 100, 'prerelease': True, 'draft': False,
            'body': 'Preview of PR #2\n\n<!-- preview-order: 2:1 -->',
            'assets': [{'id': 6, 'name': 'FAndroidTerminal-pr-2-build-2-1.apk'}],
        }
        apk = Path('FAndroidTerminal-pr-2-build-3-1.apk')
        # Never reach a network, signer or real release; these are transactional call-order fixtures.
        with patch.object(preview, 'api', return_value=release) as api:
            with patch.object(preview, 'upload_asset', side_effect=OSError('network failure')):
                with self.assertRaises(OSError):
                    preview.publish('owner/repo', run, meta, 2, apk, 'b'*64)
            api.assert_called_once_with('owner/repo', 'releases/tags/preview-pr-2')

    def test_preview_retargets_only_after_verified_upload_and_removes_old_assets_last(self):
        run, meta, pr = self.fixtures()
        apk = Path('FAndroidTerminal-pr-2-build-3-1.apk')
        release = {
            'id': 100, 'prerelease': True, 'draft': False,
            'body': 'Preview of PR #2\n\n<!-- preview-order: 2:1 -->',
            'assets': [{'id': 6, 'name': 'FAndroidTerminal-pr-2-build-2-1.apk'}],
        }
        calls = []
        def api(repo, path, **kwargs):
            calls.append(path)
            if path.startswith('releases/tags/'):
                return release
            if path == 'pulls/2':
                return pr
            return None
        def upload(*args):
            calls.append('verified upload')
            return {'id': 12, 'name': apk.name}
        def link(*args):
            calls.append('published link')
        with patch.object(preview, 'api', side_effect=api):
            with patch.object(preview, 'upload_asset', side_effect=upload), patch.object(preview, 'post_preview_link', side_effect=link):
                with redirect_stdout(io.StringIO()):
                    preview.publish('owner/repo', run, meta, 2, apk, 'b'*64)
        self.assertEqual(calls, [
            'releases/tags/preview-pr-2', 'verified upload', 'pulls/2', 'git/refs/tags/preview-pr-2',
            'releases/100', 'published link', 'releases/assets/6',
        ])

    def test_production_preflight_rejects_existing_draft_or_non_increasing_version(self):
        def missing_tag(*_):
            return urllib.error.HTTPError('https://api.github.com', 404, 'Missing', {}, None)
        own_draft = {'tag_name': 'v1.2.3', 'draft': True, 'prerelease': False}
        newer = {'tag_name': 'v1.2.2', 'draft': False, 'prerelease': False, 'body': '<!-- version-code: 100 -->'}
        for releases, label in [([own_draft], 'already uses'), ([newer], 'would not increase')]:
            with patch.object(production, 'api', side_effect=[missing_tag(), releases]):
                with self.assertRaisesRegex(ValueError, label):
                    production.verify_release_order('owner/repo', 'v1.2.3', 100)

    def test_production_manifest_detects_post_packaging_changes(self):
        with tempfile.TemporaryDirectory() as folder:
            folder = Path(folder)
            source = folder / 'production-unsigned.apk'
            source.write_bytes(b'known')
            expected = {'repository': 'owner/repo', 'run_id': 1, 'commit': 'a'*40, 'version_code': 100, 'version_name': '0.1.0'}
            (folder / 'release.json').write_text(json.dumps({**expected, 'sha256': hashlib.sha256(b'known').hexdigest()}))
            self.assertEqual(production.verify_artifact(folder, expected), source)
            source.write_bytes(b'tampered')
            with self.assertRaisesRegex(ValueError, 'identity mismatch'):
                production.verify_artifact(folder, expected)


if __name__ == '__main__':
    unittest.main()
