# SPDX-License-Identifier: GPL-3.0-only
"""Host fixtures exercise real Git and build entry points without a remote or compiler."""
from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
from threading import Barrier
import unittest

SCRIPTS = Path(__file__).resolve().parents[1] / 'scripts'
sys.path.insert(0, str(SCRIPTS))
from fetch_build_dependency import fetch, read_lock
from package_build import stage_apks


class FixtureTree(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix='android build fixture ')
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        # None of these Git commands should read a developer's config or invoke hooks.
        self.env = {key: value for key, value in os.environ.items() if not key.startswith('GIT_')}
        self.env.update(GIT_CONFIG_NOSYSTEM='1', GIT_CONFIG_GLOBAL=os.devnull,
                        GIT_TERMINAL_PROMPT='0', GIT_ALLOW_PROTOCOL='file')

    def invoke(self, cwd, *args, check=True, **env):
        return subprocess.run(
            args, cwd=cwd, env={**self.env, **env}, check=check, capture_output=True, text=True,
        )

    def write(self, relative, text, parent=None):
        path = (self.root if parent is None else parent) / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding='utf-8')
        return path

    def init_repo(self, relative):
        repo = self.root / relative
        repo.mkdir(parents=True, exist_ok=True)
        self.git(repo, 'init', '--quiet', '--object-format=sha1')
        self.git(repo, 'config', 'user.email', 'fixture@example.invalid')
        self.git(repo, 'config', 'user.name', 'Fixture')
        return repo

    def git(self, repo, *args):
        return self.invoke(repo, 'git', '-c', f'core.hooksPath={os.devnull}',
                           '-c', 'core.autocrlf=false', *args).stdout.strip()

    def commit(self, repo, message):
        self.git(repo, 'add', '-A', '--', '.')
        self.git(repo, 'commit', '--quiet', '-m', message)
        return self.git(repo, 'rev-parse', 'HEAD')

    def lock(self, *sources, schema=1):
        self.write('dependencies.lock.json', json.dumps({'schema': schema, 'sources': sources}))

    @staticmethod
    def entry(name, upstream, pin):
        return {'name': name, 'kind': 'build-dependency', 'path': f'third_party/{name}',
                'url': upstream.as_uri(), 'commit': pin}


class BuildDependencyTest(FixtureTree):
    def setUp(self):
        super().setUp()
        self.upstream = self.init_repo('upstream source')
        def record(text):
            self.write('source', text, self.upstream)
            return self.commit(self.upstream, text.strip())

        record('ancestor\n')
        self.pin = record('pinned\n')
        self.latest = record('moving tip\n')
        self.entry_spec = self.entry('dependency', self.upstream, self.pin)
        self.checkout = self.root / self.entry_spec['path']
        self.lock(self.entry_spec)

    def assert_snapshot(self, revision, contents):
        self.assertEqual(revision, self.git(self.checkout, 'rev-parse', 'HEAD'))
        self.assertEqual(contents, (self.checkout / 'source').read_text(encoding='utf-8'))
        self.assertEqual('1', self.git(self.checkout, 'rev-list', '--count', 'HEAD'))
        self.assertEqual('true', self.git(self.checkout, 'rev-parse', '--is-shallow-repository'))
        self.assertEqual('HEAD', self.git(self.checkout, 'rev-parse', '--abbrev-ref', 'HEAD'))
        self.assertEqual('', self.git(self.checkout, 'status', '--porcelain'))
        self.assertEqual(self.entry_spec['url'], self.git(self.checkout, 'remote', 'get-url', 'origin'))
        self.assertEqual([self.checkout], list(self.checkout.parent.iterdir()))

    def test_pin_does_not_follow_upstream_tip_and_clean_checkout_can_advance(self):
        fetch(self.root)
        self.assert_snapshot(self.pin, 'pinned\n')
        stamp = (self.checkout / 'source').stat().st_mtime_ns
        fetch(self.root)
        self.assertEqual(stamp, (self.checkout / 'source').stat().st_mtime_ns)
        self.assert_snapshot(self.pin, 'pinned\n')

        self.lock({**self.entry_spec, 'commit': self.latest})
        fetch(self.root)
        self.assert_snapshot(self.latest, 'moving tip\n')

    def test_interrupted_initialization_with_or_without_origin_recovers(self):
        for with_origin in (False, True):
            with self.subTest(origin=with_origin):
                name = f'interrupted-{int(with_origin)}'
                spec = self.entry(name, self.upstream, self.pin)
                self.checkout = self.init_repo(spec['path'])
                if with_origin:
                    self.git(self.checkout, 'remote', 'add', 'origin', spec['url'])
                self.lock(spec)
                fetch(self.root)
                self.assertEqual(self.pin, self.git(self.checkout, 'rev-parse', 'HEAD'))
                self.assertEqual(spec['url'], self.git(self.checkout, 'remote', 'get-url', 'origin'))
                self.assertEqual('pinned\n', (self.checkout / 'source').read_text(encoding='utf-8'))

    def test_repin_refuses_dirty_worktrees_without_modifying_user_data(self):
        fetch(self.root)
        payloads = {'source': 'local work\n', 'untracked': 'private notes\n'}
        self.lock({**self.entry_spec, 'commit': self.latest})
        for name, content in payloads.items():
            with self.subTest(path=name):
                destination = self.write(name, content, self.checkout)
                before = self.git(self.checkout, 'status', '--porcelain')
                with self.assertRaisesRegex(SystemExit, 'Preserve local dependency edits'):
                    fetch(self.root)
                self.assertEqual(before, self.git(self.checkout, 'status', '--porcelain'))
                self.assertEqual(self.pin, self.git(self.checkout, 'rev-parse', 'HEAD'))
                self.assertEqual(content, destination.read_text(encoding='utf-8'))
                if name == 'source':
                    self.write(name, 'pinned\n', self.checkout)
                else:
                    destination.unlink()

    def test_nonempty_unrelated_destination_and_wrong_origin_are_never_adopted(self):
        nonempty = self.write(f'{self.entry_spec["path"]}/notes', 'local notes\n')
        with self.assertRaisesRegex(SystemExit, 'nonempty dependency directory'):
            fetch(self.root)
        self.assertEqual('local notes\n', nonempty.read_text(encoding='utf-8'))
        self.assertFalse((self.checkout / '.git').exists())

        nonempty.unlink()
        fetch(self.root)
        unrelated = (self.root / 'other checkout').as_uri()
        self.git(self.checkout, 'remote', 'set-url', 'origin', unrelated)
        with self.assertRaisesRegex(SystemExit, 'Unexpected dependency origin'):
            fetch(self.root)
        self.assertEqual(unrelated, self.git(self.checkout, 'remote', 'get-url', 'origin'))
        self.assertEqual(self.pin, self.git(self.checkout, 'rev-parse', 'HEAD'))

    def test_missing_upstream_commit_leaves_no_staging_then_valid_pin_retries(self):
        self.lock({**self.entry_spec, 'commit': '0' * 40})
        with self.assertRaises(subprocess.CalledProcessError):
            fetch(self.root)
        self.assertEqual([], list(self.checkout.parent.iterdir()))
        self.lock(self.entry_spec)
        fetch(self.root)
        self.assert_snapshot(self.pin, 'pinned\n')

    def test_concurrent_fetches_converge_on_one_shallow_checkout(self):
        gate = Barrier(2)

        def initialize():
            gate.wait(timeout=10)
            fetch(self.root)

        with ThreadPoolExecutor(max_workers=2) as workers:
            futures = [workers.submit(initialize) for _ in range(2)]
            for future in futures:
                future.result(timeout=20)
        self.assert_snapshot(self.pin, 'pinned\n')

    def test_lock_rejects_noncanonical_paths_before_touching_checkouts(self):
        paths = ('../escape', 'third_party/../escape', 'third_party//dependency', 'elsewhere/dependency',
                 '/third_party/dependency', 'third_party/dependency/', 'third_party/.hidden')
        for path in paths:
            with self.subTest(path=path):
                self.lock(self.entry_spec, {**self.entry_spec, 'name': 'bad', 'path': path})
                with self.assertRaisesRegex(ValueError, 'dependency path'):
                    fetch(self.root)
        self.assertFalse(self.checkout.parent.exists())

    def test_lock_checks_origin_and_unique_names_and_destinations(self):
        for changes, reason in (
            ({'name': 'second'}, 'dependency path'),
            ({'path': 'third_party/second'}, 'duplicate source name'),
        ):
            self.lock(self.entry_spec, {**self.entry_spec, **changes})
            with self.assertRaisesRegex(ValueError, reason):
                read_lock(self.root)

        for url in ('http://example.invalid/src', 'https://user@example.invalid/src',
                    'https://example.invalid/src?q=1', 'https://example.invalid/src#frag',
                    'file://elsewhere/path'):
            with self.subTest(origin=url):
                self.lock({**self.entry_spec, 'url': url})
                with self.assertRaisesRegex(ValueError, 'Unsupported dependency origin'):
                    read_lock(self.root)

    def test_symlinked_ancestor_destination_or_git_dir_is_never_followed(self):
        external = self.root / 'not a checkout'
        external.mkdir()
        sentinel = self.write('sentinel', 'unchanged', external)
        for target in (self.checkout.parent, self.checkout, self.checkout / '.git'):
            with self.subTest(target=target):
                target.parent.mkdir(parents=True, exist_ok=True)
                target.symlink_to(external, target_is_directory=True)
                try:
                    with self.assertRaisesRegex(SystemExit, 'symlink'):
                        fetch(self.root)
                    self.assertTrue(target.is_symlink())
                    self.assertEqual([sentinel], list(external.iterdir()))
                    self.assertEqual('unchanged', sentinel.read_text(encoding='utf-8'))
                finally:
                    target.unlink()


class BuildPlanTest(FixtureTree):
    def test_only_a_trustworthy_docs_only_diff_can_skip_builds(self):
        repo = self.init_repo('source tree')
        self.write('runtime.txt', 'runtime', repo)
        baseline = self.commit(repo, 'initial')
        doc = 'docs/name with spaces.md'
        self.write(doc, 'notes', repo)
        self.commit(repo, 'docs')
        output = self.root / 'CI output'

        def plan(base, force='false'):
            output.write_text('existing=value\n', encoding='utf-8')
            self.invoke(repo, sys.executable, str(SCRIPTS / 'ci_plan.py'), base,
                        GITHUB_OUTPUT=str(output), FORCE_APK=force)
            return output.read_text(encoding='utf-8')

        for base, force, build in (
            (baseline, 'false', 'false'), (baseline, 'true', 'true'),
            ('unavailable-base', 'false', 'true'), ('', 'false', 'true'),
        ):
            with self.subTest(base=base, force=force):
                self.assertEqual(f'existing=value\nbuild={build}\n', plan(base, force))
        self.git(repo, 'mv', '--', doc, 'new runtime input.txt')
        self.commit(repo, 'docs moved into runtime')
        self.assertEqual('existing=value\nbuild=true\n', plan(baseline))
        self.git(repo, 'mv', '--', 'runtime.txt', 'docs/runtime.txt')
        before_move = self.git(repo, 'rev-parse', 'HEAD')
        self.commit(repo, 'runtime removed')
        self.assertEqual('existing=value\nbuild=true\n', plan(before_move))


class PackagingTest(FixtureTree):
    def test_missing_or_empty_input_cannot_replace_an_existing_artifact_and_manifest(self):
        source = self.root / 'fixture.apk'
        original = b'known input'
        source.write_bytes(original)
        stage_apks(self.root, {'preview.apk': source.name}, 'build.json', {'run_id': 12}, single=True)
        output = self.root / 'dist'
        manifest = output / 'build.json'
        before = manifest.read_bytes()
        self.assertEqual({'run_id': 12, 'sha256': hashlib.sha256(original).hexdigest()}, json.loads(before))

        source.write_bytes(b'new input')
        (self.root / 'empty.apk').touch()
        for broken, reason in (('absent.apk', 'Missing APK'), ('empty.apk', 'Empty APK')):
            with self.subTest(input=broken):
                with self.assertRaisesRegex(ValueError, reason):
                    stage_apks(self.root, {'preview.apk': source.name, 'debug.apk': broken},
                               'build.json', {'run_id': 13})
                self.assertEqual(original, (output / 'preview.apk').read_bytes())
                self.assertEqual(before, manifest.read_bytes())
                self.assertEqual({'preview.apk', 'build.json'}, {path.name for path in output.iterdir()})
                self.assertFalse(list(self.root.glob('.apk-stage-*')))


class NativeBuildTest(FixtureTree):
    def shell_tool(self, relative, script):
        self.write(relative, '#!/usr/bin/env bash\nset -euo pipefail\n' + script + '\n').chmod(0o755)

    def setUp(self):
        super().setUp()
        self.init_repo('.')
        scripts = self.root / 'scripts'
        scripts.mkdir()
        for name in ('build-proot-runtime.sh', 'fetch_build_dependency.py'):
            shutil.copyfile(SCRIPTS / name, scripts / name)
        self.write('third_party/talloc/talloc.h', 'fixture')

        proot = self.init_repo('third_party/proot')
        shmem = self.init_repo('third_party/libandroid-shmem')
        self.write('src/probe', 'upstream\n', proot)
        self.write('shmem.c', 'sprintf(symlink_path, ASHV_KEY_SYMLINK_PATH, key);\n', shmem)
        self.write('shm.h', 'fixture header\n', shmem)
        pin_proot = self.commit(proot, 'pinned PRoot')
        pin_shmem = self.commit(shmem, 'pinned shmem')
        # The copied bootstrap applies production lock validation; the shell only archives local objects.
        self.entries = (
            {**self.entry('proot', proot, pin_proot), 'url': 'https://example.invalid/proot.git'},
            {**self.entry('libandroid-shmem', shmem, pin_shmem), 'url': 'https://example.invalid/libandroid-shmem.git'},
        )
        self.lock(*self.entries)
        self.edited = {
            self.write('src/probe', 'locally edited PRoot\n', proot): 'locally edited PRoot\n',
            self.write('shmem.c', 'locally edited shmem\n', shmem): 'locally edited shmem\n',
        }
        self.write('patches/proot-android.patch', '''diff --git a/src/probe b/src/probe
--- a/src/probe
+++ b/src/probe
@@ -1 +1 @@
-upstream
+patched
''')
        self.out = self.root / 'build output'
        fake_dir = self.root / 'stub bin'
        ndk = self.root / 'mock ndk'
        bins = 'mock ndk/toolchains/llvm/prebuilt/linux-x86_64/bin'
        self.shell_tool('stub bin/uname', 'echo Linux')
        self.shell_tool(f'{bins}/clang', '''
[[ "$1" == --target=aarch64-linux-android29 ]]
while [[ "$1" != "-o" ]]; do
    if [[ "$1" == "-c" && "$2" == */shmem.c ]]; then
        grep -q 'snprintf.*getenv("TMPDIR")' "$2"
        if grep -q ASHV_KEY_SYMLINK_PATH "$2"; then exit 3; fi
    fi
    shift
done
printf object > "$2"
''')
        self.shell_tool(f'{bins}/llvm-ar', '[[ "$1" == rcsD && -s "$3" ]]; printf archive > "$2"')
        self.shell_tool(f'{bins}/llvm-strip', '''
[[ "$1" == -o ]]
if [[ "$3" == */loader/loader && ${FAIL_TEST_STRIP:-0} == 1 ]]; then
    echo 'fixture: loader strip failed' >&2
    exit 2
fi
cp "$3" "$2"
''')
        self.shell_tool('stub bin/make', '''
[[ "$1" == -C && $(cat "$2/probe") == patched ]]
mkdir -p "$2/loader"
printf runtime > "$2/proot"
printf loader > "$2/loader/loader"
''')
        self.command = ('bash', str(scripts / 'build-proot-runtime.sh'), str(ndk), '29', str(self.out))
        self.native_path = str(fake_dir) + os.pathsep + self.env['PATH']
        self.native_outputs = {'libproot.so': b'runtime', 'libproot_loader.so': b'loader'}

    def build(self, fail_strip=False):
        return self.invoke(self.root, *self.command, PATH=self.native_path, FAIL_TEST_STRIP='1' if fail_strip else '0')

    def assert_output(self, expected):
        self.assertEqual(expected, {path.name: path.read_bytes() for path in self.out.iterdir()})
        for path, text in self.edited.items():
            self.assertEqual(text, path.read_text(encoding='utf-8'))

    def test_native_build_uses_pinned_archives_and_keeps_the_prior_pair_on_strip_failure(self):
        self.build()
        self.assert_output(self.native_outputs)
        prior = {name: b'old ' + payload for name, payload in self.native_outputs.items()}
        for name, payload in prior.items():
            (self.out / name).write_bytes(payload)

        with self.assertRaises(subprocess.CalledProcessError) as failure:
            self.build(fail_strip=True)
        self.assertIn('fixture: loader strip failed', failure.exception.stderr)
        self.assert_output(prior)

    def test_native_build_refuses_an_incorrect_pin_before_publishing(self):
        self.lock(self.entries[0], {**self.entries[1], 'commit': '0' * 40})
        with self.assertRaises(subprocess.CalledProcessError) as failure:
            self.build()
        self.assertIn('missing pinned libandroid-shmem checkout', failure.exception.stderr)
        self.assert_output({})
