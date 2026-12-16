# SPDX-License-Identifier: GPL-3.0-only
import importlib.util
import json
from pathlib import Path
import hashlib
import os
import shutil
import subprocess
import sys
import tempfile
import unittest
from concurrent.futures import ThreadPoolExecutor

SCRIPTS = Path(__file__).resolve().parents[1] / 'scripts'
sys.path.insert(0, str(SCRIPTS))
from package_build import stage_apks
SCRIPT = SCRIPTS / 'fetch_build_dependency.py'
spec = importlib.util.spec_from_file_location('fetch_build_dependency', SCRIPT)
module = importlib.util.module_from_spec(spec)
spec.loader.exec_module(module)


class BuildDependencyTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.upstream = self.root / 'upstream'
        self.upstream.mkdir()
        self.git(self.upstream, 'init', '-q')
        self.git(self.upstream, 'config', 'user.email', 'fixture@example.invalid')
        self.git(self.upstream, 'config', 'user.name', 'Fixture')
        (self.upstream / 'source').write_text('first\n')
        self.git(self.upstream, 'add', 'source')
        self.git(self.upstream, 'commit', '-qm', 'first')
        self.revision = self.git(self.upstream, 'rev-parse', 'HEAD')
        (self.upstream / 'source').write_text('second\n')
        self.git(self.upstream, 'commit', '-qam', 'second')
        self.destination = self.root / 'third_party/dependency'
        self.source = {'name': 'fixture', 'kind': 'build-dependency', 'path': 'third_party/dependency',
                       'url': self.upstream.as_uri(), 'commit': self.revision}
        (self.root / 'dependencies.lock.json').write_text(json.dumps({'sources': [self.source]}))

    def git(self, directory, *args):
        return subprocess.check_output(['git', *args], cwd=directory, text=True, stderr=subprocess.DEVNULL).strip()

    def test_fresh_fetch_uses_pinned_commit_with_one_commit_history_and_is_repeatable(self):
        module.fetch(self.root)
        self.assertEqual(self.git(self.destination, 'rev-parse', 'HEAD'), self.revision)
        self.assertEqual(self.git(self.destination, 'rev-list', '--count', 'HEAD'), '1')
        self.assertEqual((self.destination / 'source').read_text(), 'first\n')
        module.fetch(self.root)

    def test_interrupted_initialization_can_resume(self):
        self.destination.mkdir(parents=True)
        self.git(self.destination, 'init', '-q')
        self.git(self.destination, 'remote', 'add', 'origin', self.source['url'])
        module.fetch(self.root)
        self.assertEqual(self.git(self.destination, 'rev-parse', 'HEAD'), self.revision)

    def test_local_edits_are_preserved(self):
        module.fetch(self.root)
        source = self.destination / 'source'
        source.write_text('local work\n')
        with self.assertRaisesRegex(SystemExit, 'Preserve local dependency edits'):
            module.fetch(self.root)
        self.assertEqual(source.read_text(), 'local work\n')

    def test_unrelated_directory_is_preserved(self):
        self.destination.mkdir(parents=True)
        (self.destination / 'notes').write_text('local notes\n')
        with self.assertRaisesRegex(SystemExit, 'nonempty dependency directory'):
            module.fetch(self.root)
        self.assertEqual((self.destination / 'notes').read_text(), 'local notes\n')

    def test_wrong_origin_is_rejected(self):
        module.fetch(self.root)
        self.git(self.destination, 'remote', 'set-url', 'origin', 'https://example.invalid/other.git')
        with self.assertRaisesRegex(SystemExit, 'Unexpected dependency origin'):
            module.fetch(self.root)


    def update_lock(self, **changes):
        (self.root / 'dependencies.lock.json').write_text(json.dumps({'schema': 1, 'sources': [{**self.source, **changes}]}))

    def test_failed_fresh_fetch_leaves_no_pseudo_checkout(self):
        self.update_lock(commit='0'*40)
        with self.assertRaises(subprocess.CalledProcessError):
            module.fetch(self.root)
        self.assertFalse(self.destination.exists())
        self.assertEqual(list(self.destination.parent.iterdir()), [])
        self.update_lock()
        module.fetch(self.root)
        self.assertEqual(self.git(self.destination, 'rev-parse', 'HEAD'), self.revision)

    def test_two_fresh_fetches_share_one_valid_destination(self):
        with ThreadPoolExecutor(max_workers=2) as pool:
            list(pool.map(lambda _: module.fetch(self.root), range(2)))
        self.assertEqual(self.git(self.destination, 'rev-parse', 'HEAD'), self.revision)
        self.assertEqual(list(self.destination.parent.iterdir()), [self.destination])

    def test_lock_rejects_paths_outside_source_quarantine(self):
        for relative in ['../escape', 'third_party/../escape', 'third_party//dependency', 'elsewhere/dependency']:
            with self.subTest(relative=relative):
                self.update_lock(path=relative)
                with self.assertRaisesRegex(ValueError, 'dependency path'):
                    module.fetch(self.root)
        self.assertFalse(self.destination.exists())

    def test_refuses_symlink_ancestor(self):
        unsafe = self.root / 'not-a-checkout'
        unsafe.mkdir()
        self.destination.parent.symlink_to(unsafe, target_is_directory=True)
        with self.assertRaisesRegex(SystemExit, 'symlink'):
            module.fetch(self.root)
        self.assertEqual(list(unsafe.iterdir()), [])

    def test_legacy_checkout_without_remote_can_resume(self):
        self.destination.mkdir(parents=True)
        self.git(self.destination, 'init', '-q')
        module.fetch(self.root)
        self.assertEqual(self.git(self.destination, 'rev-parse', 'HEAD'), self.revision)

    def test_ci_build_plan_is_conservative(self):
        out = self.root / 'output'
        env = dict(os.environ, GITHUB_OUTPUT=str(out), FORCE_APK='false')
        head = self.git(self.upstream, 'rev-parse', 'HEAD')
        (self.upstream / 'docs').mkdir()
        (self.upstream / 'docs/name with spaces.md').write_text('notes')
        self.git(self.upstream, 'add', 'docs')
        self.git(self.upstream, 'commit', '-qm', 'docs')
        plan = [sys.executable, str(SCRIPTS / 'ci_plan.py')]
        def result(base, **settings):
            out.write_text('')
            subprocess.run([*plan, base], cwd=self.upstream, env={**env, **settings}, check=True,
                           stdout=subprocess.DEVNULL)
            return out.read_text()
        self.assertEqual(result(head), 'build=false\n')
        self.assertEqual(result(head, FORCE_APK='true'), 'build=true\n')
        self.assertEqual(result('unavailable-base'), 'build=true\n')
        self.git(self.upstream, 'mv', 'docs/name with spaces.md', 'runtime.txt')
        self.git(self.upstream, 'commit', '-qm', 'now a build input')
        self.assertEqual(result(head), 'build=true\n')

    def test_failed_packaging_keeps_existing_outputs_and_metadata(self):
        source = self.root / 'fixture.apk'
        source.write_bytes(b'known input')
        stage_apks(self.root, {'out.apk': source.name}, 'build.json', {}, single=True)
        output = self.root / 'dist/out.apk'
        metadata = self.root / 'dist/build.json'
        self.assertEqual(json.loads(metadata.read_text())['sha256'], hashlib.sha256(b'known input').hexdigest())
        source.write_bytes(b'new input')
        with self.assertRaisesRegex(ValueError, 'Missing APK'):
            stage_apks(self.root, {'out.apk': source.name, 'absent.apk': 'missing.apk'}, 'build.json', {})
        self.assertEqual(output.read_bytes(), b'known input')
        self.assertEqual(json.loads(metadata.read_text())['sha256'], hashlib.sha256(b'known input').hexdigest())
        self.assertFalse(list(self.root.glob('.apk-stage-*')))

    def test_native_build_uses_pinned_bytes_and_publishes_pair_only_on_success(self):
        # Real shell and git archive; synthetic fixture source and fake toolchain, no compiler or device.
        (self.root / 'scripts').mkdir()
        for name in ('build-proot-runtime.sh', 'fetch_build_dependency.py'):
            shutil.copyfile(SCRIPTS / name, self.root / 'scripts' / name)
        self.git(self.root, 'init', '-q')
        third = self.root / 'third_party'
        third.mkdir()
        (third / 'talloc').mkdir()
        (third / 'talloc/talloc.h').write_text('mock')
        sources = []
        for name in ('proot', 'libandroid-shmem'):
            repo = third / name
            repo.mkdir()
            self.git(repo, 'init', '-q')
            self.git(repo, 'config', 'user.email', 'fixture@example.invalid')
            self.git(repo, 'config', 'user.name', 'Fixture')
            if name == 'proot':
                (repo / 'src').mkdir()
                probe = repo / 'src/probe'
                probe.write_text('upstream\n')
            else:
                probe = repo / 'shmem.c'
                probe.write_text('sprintf(symlink_path, ASHV_KEY_SYMLINK_PATH, key);\n')
                (repo / 'shm.h').write_text('mock header\n')
            self.git(repo, 'add', '.')
            self.git(repo, 'commit', '-qm', 'pinned')
            probe.write_text('locally edited\n')
            sources.append({
                'name': name, 'kind': 'build-dependency', 'path': f'third_party/{name}',
                'url': f'https://example.invalid/{name}.git', 'commit': self.git(repo, 'rev-parse', 'HEAD'),
            })
        (self.root / 'dependencies.lock.json').write_text(json.dumps({'schema': 1, 'sources': sources}))
        patches = self.root / 'patches'
        patches.mkdir()
        (patches / 'proot-android.patch').write_text(
            'diff --git a/src/probe b/src/probe\n--- a/src/probe\n+++ b/src/probe\n@@ -1 +1 @@\n-upstream\n+patched\n')
        fake = self.root / 'mock-bin'
        ndk = self.root / 'ndk'
        bins = ndk / 'toolchains/llvm/prebuilt/linux-x86_64/bin'
        fake.mkdir()
        bins.mkdir(parents=True)
        def stub(path, script):
            path.write_text('#!/usr/bin/env bash\nset -euo pipefail\n' + script + '\n')
            path.chmod(0o755)
        stub(fake / 'uname', 'echo Linux')
        stub(bins / 'clang', 'while [[ "$1" != "-o" ]]; do shift; done; printf object > "$2"')
        stub(bins / 'llvm-ar', 'printf archive > "$2"')
        stub(bins / 'llvm-strip', '[[ "$1" == -o ]]; if [[ "$3" == */loader/loader && ${FAIL_TEST_STRIP:-0} == 1 ]]; then exit 2; fi; cp "$3" "$2"')
        stub(fake / 'make', '[[ "$1" == -C && $(cat "$2/probe") == patched ]]; mkdir -p "$2/loader"; printf runtime > "$2/proot"; printf loader > "$2/loader/loader"')
        env = {**os.environ, 'PATH': str(fake) + os.pathsep + os.environ['PATH']}
        out = self.root / 'build output'
        command = ['bash', str(self.root / 'scripts/build-proot-runtime.sh'), str(ndk), '29', str(out)]
        subprocess.run(command, cwd=self.root, env=env, capture_output=True, text=True, check=True)
        self.assertEqual((out / 'libproot.so').read_text(), 'runtime')
        self.assertEqual((out / 'libproot_loader.so').read_text(), 'loader')
        (out / 'libproot.so').write_text('old runtime')
        (out / 'libproot_loader.so').write_text('old loader')
        with self.assertRaises(subprocess.CalledProcessError):
            subprocess.run(command, cwd=self.root, env={**env, 'FAIL_TEST_STRIP': '1'}, capture_output=True, text=True, check=True)
        self.assertEqual((out / 'libproot.so').read_text(), 'old runtime')
        self.assertEqual((out / 'libproot_loader.so').read_text(), 'old loader')
        self.assertFalse(list(out.glob('.work.*')))
