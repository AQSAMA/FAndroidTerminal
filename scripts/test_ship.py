# SPDX-License-Identifier: GPL-3.0-or-later
"""The rules of ship.py that a wrong release would come from. The same file in sheaf, curiosity and FAndroidTerminal."""
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path
from unittest import mock

sys.path.insert(0, str(Path(__file__).resolve().parent))
import ship  # noqa: E402

COMMIT = "a" * 40


def order(version):
    return ship.precedence(ship.VERSION.fullmatch(version))


class Versions(unittest.TestCase):
    def test_counts_on_from_the_newest(self):
        for asked, tags, expected in [
            ("patch", [], "0.1.0"),
            ("beta", [], "0.1.0-beta.1"),
            ("patch", ["v1.2.3"], "1.2.4"),
            ("minor", ["v1.2.3"], "1.3.0"),
            ("major", ["v1.2.3"], "2.0.0"),
            ("beta", ["v1.2.3"], "1.2.4-beta.1"),
            ("beta", ["v1.2.3", "v1.3.0-beta.9"], "1.3.0-beta.10"),
            ("patch", ["v1.2.3", "v1.3.0-beta.9"], "1.3.0"),
            ("minor", ["v1.9.0", "v1.10.0"], "1.11.0"),
            ("patch", ["v1.2.3", "nightly", "v2-old"], "1.2.4"),
            ("v3.0.0-rc.1", ["v1.2.3"], "3.0.0-rc.1"),
        ]:
            with self.subTest(asked=asked, tags=tags):
                self.assertEqual(expected, ship.next_version(asked, tags, "0.1.0"))

    def test_refuses_what_is_no_version(self):
        for asked in ("", "1.2", "latest", "1.2.3; rm -rf /", "1.2.3-", "1.2.3\n"):
            with self.subTest(asked=asked), self.assertRaises(ValueError):
                ship.next_version(asked, [], "0.1.0")

    def test_a_prerelease_comes_before_its_release(self):
        versions = ["1.0.0-alpha.2", "1.0.0-beta.2", "1.0.0-beta.10", "1.0.0", "1.0.1-beta.1", "1.10.0"]
        self.assertEqual(versions, sorted(reversed(versions), key=order))


class Resolving(unittest.TestCase):
    """`resolve`, with GitHub's answers made up."""

    def resolve(self, source="main", version="patch", publish=False, tags=(), status="identical", head="me/app"):
        answers = {
            "repos/me/app/pulls/12": {"head": {"sha": COMMIT, "repo": {"full_name": head}}},
            f"repos/me/app/commits/{source}": {"sha": COMMIT},
            f"repos/me/app/compare/main...{COMMIT}": {"status": status},
            "repos/me/app/git/matching-refs/tags/v": [{"ref": f"refs/tags/{tag}"} for tag in tags],
        }
        given = {}
        arguments = mock.Mock(source=source, version=version, publish=publish)
        settings = {"name": "App", "release": {"first_version": "0.1.0"}}
        with mock.patch.dict("os.environ", {"GITHUB_REPOSITORY": "me/app"}), \
                mock.patch.object(ship, "api", lambda path, *_, **__: answers[path]), \
                mock.patch.object(ship, "config", lambda: settings), \
                mock.patch.object(ship, "summary"), \
                mock.patch.object(ship, "emit", lambda **values: given.update(values)):
            ship.command_resolve(arguments)
        return given

    def test_releases_merged_commits_only(self):
        self.assertEqual("v1.0.1", self.resolve(publish=True, tags=["v1.0.0"], status="behind")["tag"])
        for reason in ({"status": "ahead"}, {"status": "diverged"}, {"source": "12"}):
            with self.subTest(reason=reason), self.assertRaises(SystemExit):
                self.resolve(publish=True, **reason)

    def test_never_goes_back_or_repeats(self):
        for version in ("1.0.0", "0.9.0", "1.0.0-beta.1"):
            with self.subTest(version=version), self.assertRaises(SystemExit):
                self.resolve(publish=True, version=version, tags=["v1.0.0"])

    def test_only_merged_commits_get_the_release_key(self):
        self.assertFalse(self.resolve()["preview"])
        self.assertTrue(self.resolve(source="12")["preview"])
        self.assertTrue(self.resolve(source="topic", status="ahead")["preview"])

    def test_refuses_forks_and_odd_names(self):
        for source in ({"source": "12", "head": "someone/app"}, {"source": "../main"}, {"source": "a b"}):
            with self.subTest(source=source), self.assertRaises(SystemExit):
                self.resolve(**source)

    def test_the_version_code_is_one_android_takes_and_above_earlier_ones(self):
        self.assertTrue(3_000_000 < self.resolve()["code"] < 2_100_000_000)


class Passing(unittest.TestCase):
    def test_ignores_what_cannot_change_a_build(self):
        with tempfile.TemporaryDirectory() as folder:
            def commit(name, text):
                (Path(folder) / name).write_text(text)
                subprocess.run(["git", "add", "-A"], cwd=folder, check=True)
                subprocess.run(["git", "-c", "user.name=t", "-c", "user.email=t@t", "-c", "commit.gpgsign=false",
                                "commit", "-qm", name], cwd=folder, check=True)
                return ship.fingerprint(folder, ["*.md"])

            subprocess.run(["git", "init", "-q"], cwd=folder, check=True)
            first = commit("main.kt", "1")
            self.assertEqual(first, commit("README.md", "words"))
            self.assertNotEqual(first, commit("main.kt", "2"))

    def test_a_fork_cannot_say_that_something_passed(self):
        def artifact(run, head, expired=False):
            return {"expired": expired, "workflow_run": {"id": run, "repository_id": 1, "head_repository_id": head}}

        def asked(*artifacts):
            with mock.patch.object(ship, "api", lambda *_, **__: {"artifacts": list(artifacts)}):
                return ship.passed_run("me/app", "passed-check-x")

        self.assertIsNone(asked(artifact(5, 2), artifact(6, 1, expired=True)))
        self.assertEqual(7, asked(artifact(5, 2), artifact(7, 1)))


if __name__ == "__main__":
    unittest.main()
