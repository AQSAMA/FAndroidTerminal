# SPDX-License-Identifier: GPL-3.0-only
"""Offline shell tests. All package managers and transfers are mocks."""
import gzip
import hashlib
import io
import os
from pathlib import Path
import shlex
import shutil
import subprocess
import tarfile
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / 'core/sessions/src/main/assets/fandroid-tools'
REAL_SHA = 'fae5be262d693b7c5e562856cc473e59e741772936db0c0600ac0d5ed5bd088b'
REAL_BYTES = '78513091'
REAL_URL = 'https://github.com/anomalyco/opencode/releases/download/v1.19.5/opencode-linux-arm64.tar.gz'


class GuestToolsTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory(prefix='fandroid-tools-test-')
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.tools = self.root / 'tools'
        self.scratch = self.root / 'scratch'
        self.bin = self.root / 'guest bin'
        self.release = self.root / 'os-release'
        self.log = self.root / 'calls.log'
        self.archive = self.root / 'fixture.tar.gz'
        self.script = self.root / 'fandroid-tools'
        for directory in (self.tools, self.scratch, self.bin):
            directory.mkdir()
        self.release.write_text('NAME="Debian GNU/Linux"\nID=debian\n')
        for tool in ('cat', 'cp', 'env', 'gzip', 'install', 'mkdir', 'mktemp', 'mv', 'rm', 'sha256sum', 'tar', 'wc'):
            executable = shutil.which(tool)
            if executable is None:
                self.skipTest('Local fixture requires ' + tool)
            (self.tools / tool).symlink_to(executable)
        self.fake('uname', 'case "$1" in -s) echo Linux ;; -m) echo "$TEST_MACHINE" ;; esac')
        self.fake('id', 'printf "%s\\n" "$TEST_UID"')
        self.fake('dpkg', 'printf "%s\\n" "$TEST_ARCH"')
        self.fake('getconf', 'printf "%s\\n" "$TEST_LIBC"')
        self.fake('apt-get', 'printf "apt-get %s\\n" "$*" >> "$TEST_LOG"; [ "$TEST_APT_FAIL" != "$1" ]')
        self.fake('apk', 'printf "apk %s\\n" "$*" >> "$TEST_LOG"; [ "$TEST_APK_FAIL" != 1 ]')
        self.fake('python3', 'printf "python3 probe\\n" >> "$TEST_LOG"')
        self.fake('git', 'printf "git %s\\n" "$*" >> "$TEST_LOG"')
        self.fake('curl', """printf "curl %s\\n" "$*" >> "$TEST_LOG"
if [ "$TEST_SIGNAL" = 1 ]; then kill -TERM "$PPID"; exit 1; fi
[ "$TEST_CURL_FAIL" != 1 ] || exit 7
while [ "$#" -gt 0 ]; do
    if [ "$1" = -o ]; then cp "$TEST_ARCHIVE" "$2"; exit; fi
    shift
done
exit 2""")
        self.env = {
            'PATH': str(self.tools), 'TEST_LOG': str(self.log), 'TEST_ARCHIVE': str(self.archive),
            'TEST_MACHINE': 'aarch64', 'TEST_UID': '0', 'TEST_ARCH': 'arm64', 'TEST_LIBC': 'glibc 2.39',
            'TEST_APT_FAIL': '', 'TEST_APK_FAIL': '0', 'TEST_SIGNAL': '0', 'TEST_CURL_FAIL': '0',
            'OPENCODE_FIXTURE_TOKEN': 'must-not-reach-version-check', 'HOME': str(self.root),
        }
        # Fixtures swap the OS paths and the bytes pin only. There is no production test-mode switch.
        self.source = SCRIPT.read_text(encoding='utf-8')
        self.write_fixture()

    def fake(self, name, contents):
        executable = self.tools / name
        executable.write_text('#!/bin/sh\nset -eu\n' + contents + '\n')
        executable.chmod(0o755)

    def write_fixture(self, executable=True, version='1.19.5'):
        source = io.BytesIO()
        with gzip.GzipFile(fileobj=source, mode='wb', mtime=0) as compressed:
            with tarfile.open(mode='w', fileobj=compressed) as archive:
                body = ("""#!/bin/sh
[ "$1" = --version ] || exit 2
[ -z "${OPENCODE_FIXTURE_TOKEN:-}" ] || exit 3
[ "$HOME" = "$(dirname "$XDG_CONFIG_HOME")" ] || exit 4
printf '%s\\n' """ + shlex.quote(version) + '\n').encode()
                entry = tarfile.TarInfo('opencode' if executable else 'unexpected-member')
                entry.size = len(body)
                archive.addfile(entry, io.BytesIO(body))
        payload = source.getvalue()
        self.archive.write_bytes(payload)
        script = self.source.replace('OS_RELEASE=/etc/os-release', 'OS_RELEASE=' + shlex.quote(str(self.release)))
        script = script.replace('BIN_DIR=/usr/local/bin', 'BIN_DIR=' + shlex.quote(str(self.bin)))
        script = script.replace('SCRATCH=/tmp', 'SCRATCH=' + shlex.quote(str(self.scratch)))
        script = script.replace('OPENCODE_BYTES=' + REAL_BYTES, 'OPENCODE_BYTES=' + str(len(payload)))
        script = script.replace(REAL_SHA, hashlib.sha256(payload).hexdigest())
        self.script.write_text(script)

    def run_tool(self, *args, **overrides):
        return subprocess.run(['/bin/sh', str(self.script), *args], env={**self.env, **overrides}, cwd=self.root,
                              text=True, capture_output=True, timeout=5)

    def logged(self):
        return self.log.read_text().splitlines() if self.log.exists() else []

    def assert_clean(self):
        self.assertEqual(list(self.scratch.iterdir()), [])
        self.assertFalse(list(self.bin.glob('.opencode.*')))

    def test_help_and_invalid_argument_have_no_side_effects(self):
        help_output = self.run_tool('--help')
        self.assertEqual(help_output.returncode, 0)
        self.assertIn('Debian, Ubuntu or Alpine', help_output.stdout)
        self.assertIn('OpenCode 1.19.5 ARM64 glibc', help_output.stdout)
        self.assertEqual(self.run_tool().returncode, 2)
        self.assertEqual(self.run_tool('base', 'extra').returncode, 2)
        self.assertEqual(self.logged(), [])

    def test_known_distribution_chooses_its_native_package_manager(self):
        self.release.write_text('NAME=Alpine\nID="alpine"\n')
        result = self.run_tool('base')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.logged(), ['apk add --no-cache ca-certificates curl git python3 py3-pip tar xz',
                                          'python3 probe', 'git --version'])
        self.log.unlink()
        self.release.write_text("ID='ubuntu'\n")
        result = self.run_tool('base')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(self.logged(), ['apt-get update -o APT::Update::Error-Mode=any',
                                          'apt-get install -y --no-install-recommends -- ca-certificates curl git python3 python3-venv tar xz-utils',
                                          'python3 probe', 'git --version'])

    def test_bad_context_or_unavailable_manager_does_not_fall_back(self):
        for release in ('ID=unknown\n', 'ID=debian\nID=ubuntu\n', 'NAME=Android\n'):
            self.release.write_text(release)
            self.assertEqual(self.run_tool('base').returncode, 1)
        self.release.write_text('ID=debian\n')
        self.assertIn('Android root is not required', self.run_tool('base', TEST_UID='1000').stderr)
        self.release.write_text('ID=alpine\n')
        (self.tools / 'apk').unlink()
        self.assertIn("Missing 'apk'", self.run_tool('base').stderr)
        self.assertEqual(self.logged(), [])

    def test_package_manager_failure_stops_before_install_or_probes(self):
        result = self.run_tool('base', TEST_APT_FAIL='update')
        self.assertEqual(result.returncode, 1)
        self.assertIn('index refresh failed', result.stderr)
        self.assertEqual(self.logged(), ['apt-get update -o APT::Update::Error-Mode=any'])
        self.log.unlink()
        result = self.run_tool('base', TEST_APT_FAIL='install')
        self.assertEqual(result.returncode, 1)
        self.assertIn('changes already applied may remain', result.stderr)
        self.assertFalse(any('probe' in line for line in self.logged()))

    def test_opencode_pin_and_compatibility_gates(self):
        self.assertIn('OPENCODE_SHA256=' + REAL_SHA, self.source)
        self.assertIn('OPENCODE_BYTES=' + REAL_BYTES, self.source)
        self.assertIn('OPENCODE_URL=' + REAL_URL, self.source)
        for args in [{'TEST_ARCH': 'amd64'}, {'TEST_MACHINE': 'x86_64'}, {'TEST_LIBC': 'musl'}]:
            self.assertEqual(self.run_tool('opencode', **args).returncode, 1)
        self.release.write_text('ID=alpine\n')
        self.assertIn('ARM64 glibc', self.run_tool('opencode').stderr)
        self.assertEqual(self.logged(), [])

    def test_verified_opencode_replaces_the_previous_file_only_on_success(self):
        target = self.bin / 'opencode'
        target.write_text('old executable')
        result = self.run_tool('opencode')
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn('Installed OpenCode 1.19.5', result.stdout)
        self.assertTrue(os.access(target, os.X_OK))
        self.assertIn('printf', target.read_text())
        self.assertIn(REAL_URL, self.logged()[0])
        self.assertIn('--proto-redir =https', self.logged()[0])
        self.assert_clean()

    def test_bad_downloads_archive_or_version_do_not_replace_existing_binary(self):
        target = self.bin / 'opencode'
        target.write_bytes(b'previous executable')
        failed = self.run_tool('opencode', TEST_CURL_FAIL='1')
        self.assertIn('Download failed', failed.stderr)
        original = self.archive.read_bytes()
        self.archive.write_bytes(original[:-1])
        self.assertIn('size mismatch', self.run_tool('opencode').stderr)
        self.archive.write_bytes(original[:-1] + bytes([original[-1] ^ 1]))
        self.assertIn('checksum mismatch', self.run_tool('opencode').stderr)
        self.write_fixture(executable=False)
        self.assertIn('Could not read', self.run_tool('opencode').stderr)
        self.write_fixture(version='99.0')
        self.assertIn('Unexpected OpenCode version', self.run_tool('opencode').stderr)
        self.assertEqual(target.read_bytes(), b'previous executable')
        self.assert_clean()

    def test_interruption_cleans_private_staging_and_keeps_previous_binary(self):
        target = self.bin / 'opencode'
        target.write_text('previous executable')
        result = self.run_tool('opencode', TEST_SIGNAL='1')
        self.assertEqual(result.returncode, 143, result.stderr)
        self.assertIn('Interrupted', result.stderr)
        self.assertEqual(target.read_text(), 'previous executable')
        self.assert_clean()


if __name__ == '__main__':
    unittest.main()
