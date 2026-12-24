#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""Build, test and release from anywhere: one tool, the same file in sheaf, curiosity and FAndroidTerminal.

    scripts/ship.py status                         what is running, what passed, what was released
    scripts/ship.py test                           run CI on the current branch
    scripts/ship.py build --pr 12                  an installable APK of a pull request, downloaded here
    scripts/ship.py release minor                  the next minor version of main, signed and published
    scripts/ship.py release 1.4.0-beta.1 --draft   an exact version, left as a draft
    scripts/ship.py cost                           what CI cost (needs the Blacksmith CLI)
    scripts/ship.py doctor                         is this machine and are the repositories set up

Add `-R all`, or `-R sheaf,curiosity`, to act on several repositories at once. Only Python 3.11 and an
authenticated `gh` are needed. What differs between the repositories is in `ship.toml`.

The `plan`, `resolve`, `sign` and `publish` commands are what the workflows themselves run.
"""
import argparse
import base64
import fnmatch
import hashlib
import json
import os
import re
import shutil
import subprocess
import sys
import tempfile
import time
import tomllib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
FLEET = ("sheaf", "curiosity", "FAndroidTerminal")
VERSION = re.compile(r"(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z]+(?:[.-][0-9A-Za-z]+)*))?")
# Version codes count minutes from here, so they rise by themselves whatever workflow or repository makes them.
CODE_EPOCH = 1_577_836_800  # 2020-01-01


def fail(message):
    raise SystemExit(f"::error::{message}" if os.getenv("GITHUB_ACTIONS") else f"ship: {message}")


def run(*command, **options):
    return subprocess.run([str(part) for part in command], check=True, text=True, **options)


def output(*command, **options):
    return run(*command, stdout=subprocess.PIPE, **options).stdout.strip()


def gh(*arguments, allow_failure=False):
    result = subprocess.run(["gh", *map(str, arguments)], text=True, capture_output=True)
    if result.returncode and not allow_failure:
        fail(f"gh {' '.join(map(str, arguments[:3]))} failed: {result.stderr.strip() or result.stdout.strip()}")
    return None if result.returncode else result.stdout.strip()


def api(path, *arguments, allow_failure=False):
    text = gh("api", path, *arguments, allow_failure=allow_failure)
    return json.loads(text) if text else None


def config(root=ROOT):
    return tomllib.loads((root / "ship.toml").read_text(encoding="utf-8"))


def emit(**values):
    """Hands values to the next steps, and prints them."""
    for name, value in values.items():
        value = str(value).lower() if isinstance(value, bool) else str(value)
        if "\n" in value:
            fail(f"The {name} output may not span lines")
        print(f"{name}={value}")
        if path := os.getenv("GITHUB_OUTPUT"):
            with open(path, "a", encoding="utf-8") as file:
                file.write(f"{name}={value}\n")


def summary(text):
    print(text)
    if path := os.getenv("GITHUB_STEP_SUMMARY"):
        with open(path, "a", encoding="utf-8") as file:
            file.write(text + "\n")


# --- What already passed -------------------------------------------------------------------------------------------


def matches(path, patterns):
    return any(fnmatch.fnmatchcase(path, pattern) for pattern in patterns)


def fingerprint(root, ignore=(), only=("*",)):
    """A digest of the committed files that can change a build. Git already hashed their contents."""
    tree = subprocess.run(["git", "ls-tree", "-r", "-z", "HEAD"], cwd=root, check=True, stdout=subprocess.PIPE).stdout
    digest = hashlib.sha256()
    for entry in tree.split(b"\0"):
        if entry:
            path = os.fsdecode(entry.split(b"\t", 1)[1])
            if matches(path, only) and not matches(path, ignore):
                digest.update(entry + b"\0")
    return digest.hexdigest()[:32]


def passed_run(repo, marker):
    """The run that recorded a marker. A fork can upload any artifact it likes, so only this repository's count."""
    found = api(f"repos/{repo}/actions/artifacts?name={marker}&per_page=30", allow_failure=True) or {}
    for artifact in found.get("artifacts", []):
        source = artifact.get("workflow_run") or {}
        if not artifact["expired"] and source.get("head_repository_id") == source.get("repository_id"):
            return source["id"]
    return None


def command_plan(args):
    """Decides which checks these exact files still need. A pull request's pass counts for the merge that follows."""
    repo = os.environ["GITHUB_REPOSITORY"]
    files = fingerprint(Path.cwd(), config()["ci"]["ignore"])
    emit(fingerprint=files)
    skipped = []
    for check in args.checks:
        source = None if args.force else passed_run(repo, f"passed-{check}-{files}")
        emit(**{check: source is None, f"{check}-run": source or ""})
        if source:
            skipped.append(f"- **{check}** already passed on exactly these files in "
                           f"[run {source}](https://github.com/{repo}/actions/runs/{source})")
    if skipped:
        summary("### Nothing changed since these passed\n\n" + "\n".join(skipped))


# --- Releasing, inside a workflow -----------------------------------------------------------------------------------


def precedence(match):
    """Orders versions: a pre-release comes before its release, and its numbers count as numbers."""
    suffix = match[4]
    parts = [(0, int(p), "") if p.isdigit() else (1, 0, p) for p in re.findall(r"\d+|[A-Za-z]+", suffix or "")]
    return (int(match[1]), int(match[2]), int(match[3]), suffix is None, parts)


def next_version(asked, tags, current):
    """`patch`, `minor`, `major` or `beta` count on from the newest version; anything else is the version itself."""
    if asked not in {"patch", "minor", "major", "beta"}:
        asked = asked.removeprefix("v")
        if not VERSION.fullmatch(asked):
            raise ValueError(f"{asked!r} is not patch, minor, major, beta or a version like 1.4.0 or 1.4.0-beta.1")
        return asked
    known = [m for tag in tags if (m := VERSION.fullmatch(tag.removeprefix("v")))]
    stable = max((m for m in known if not m[4]), key=precedence, default=None)
    latest = max(known, key=precedence, default=None)
    if latest is None:
        base = VERSION.fullmatch(current)
        first = f"{base[1]}.{base[2]}.{base[3]}"
        return f"{first}-beta.1" if asked == "beta" else first
    major, minor, patch = (int(latest[i]) for i in (1, 2, 3))
    if asked == "beta":
        if latest[4]:
            count = re.search(r"(\d+)$", latest[4])
            number = int(count[1]) + 1 if count else 1
            return f"{major}.{minor}.{patch}-beta.{number}"
        return f"{major}.{minor}.{patch + 1}-beta.1"
    major, minor, patch = (int(stable[i]) for i in (1, 2, 3)) if stable else (0, 0, 0)
    bumped = {"major": (major + 1, 0, 0), "minor": (major, minor + 1, 0), "patch": (major, minor, patch + 1)}[asked]
    # Betas of the next version are finished by releasing that version, not by jumping past it.
    if latest[4] and (target := tuple(int(latest[i]) for i in (1, 2, 3))) > bumped:
        bumped = target
    return ".".join(map(str, bumped))


def command_resolve(args):
    """Turns what was asked for into a commit, a version and a version code."""
    repo, settings = os.environ["GITHUB_REPOSITORY"], config()
    source = (args.source or "main").strip().removeprefix("#")
    pull = source if re.fullmatch(r"[1-9][0-9]{0,6}", source) else ""
    if pull:
        head = api(f"repos/{repo}/pulls/{pull}")["head"]
        if (head["repo"] or {}).get("full_name") != repo:
            fail(f"#{pull} comes from a fork. Read it, then push it to a branch here to build it.")
        commit = head["sha"]
    else:
        if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9._/-]*", source) or ".." in source:
            fail(f"{source!r} is not a branch, a tag, a commit or a pull request number")
        commit = api(f"repos/{repo}/commits/{source}")["sha"]
    if not re.fullmatch(r"[0-9a-f]{40}", commit):
        fail("GitHub returned no commit")
    code = (int(time.time()) - CODE_EPOCH) // 60
    # Only merged commits are signed with the release key. Everything else is a preview, whoever asked for it.
    preview = bool(pull) or api(f"repos/{repo}/compare/main...{commit}")["status"] not in {"identical", "behind"}
    if args.publish:
        if preview:
            fail(f"{source} is not on main. It can be built, not released: merge it, then release main.")
        tags = [ref["ref"].removeprefix("refs/tags/") for ref in api(f"repos/{repo}/git/matching-refs/tags/v")]
        try:
            version = next_version(args.version or "patch", tags, settings["release"]["first_version"])
        except ValueError as error:
            fail(error)
        if f"v{version}" in tags:
            fail(f"v{version} is already released")
        newest = max((m for t in tags if (m := VERSION.fullmatch(t[1:]))), key=precedence, default=None)
        if newest and precedence(VERSION.fullmatch(version)) < precedence(newest):
            fail(f"{version} is older than the newest release, {newest[0]}")
    else:
        base = args.version if args.version and VERSION.fullmatch(args.version) else settings["release"]["first_version"]
        version = f"{base.split('-')[0]}-{f'pr{pull}' if pull else 'dev'}.{commit[:7]}"
    emit(commit=commit, version=version, code=code, tag=f"v{version}", pull=pull, preview=preview,
         prerelease="-" in version, name=f"{settings['name']}-{version}")
    summary(f"### {settings['name']} {version}\n\nFrom `{source}` at `{commit[:12]}`, version code `{code}`"
            f"{', to be published' if args.publish else ', build only'}.")


def build_tools():
    root = Path(os.environ["ANDROID_HOME"]) / "build-tools"
    return max(root.iterdir(), key=lambda p: [int(n) for n in re.findall(r"\d+", p.name)])


def command_sign(args):
    """Signs every APK and AAB in a folder with the key in the environment, then checks what came out."""
    tools, folder = build_tools(), Path(args.folder)
    names = ("ANDROID_KEYSTORE_BASE64", "ANDROID_KEYSTORE_PASSWORD", "ANDROID_KEY_ALIAS", "ANDROID_KEY_PASSWORD")
    missing = [name for name in names if not os.getenv(name)]
    throwaway = config()["release"].get("preview_key", {})
    if args.preview or (len(missing) == len(names) and throwaway.get("released")):
        if not throwaway:
            fail("ship.toml names no preview key")
        password = throwaway["password"]
        content = base64.b64encode(Path(throwaway["file"]).expanduser().read_bytes()).decode()
        os.environ.update(zip(names, (content, password, throwaway["alias"], password)))
        summary("Signed with the preview key.\n")
    elif missing:
        fail(f"Missing signing secrets: {', '.join(missing)}. See docs/RELEASING.md")
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as directory:
        key = Path(directory) / "key"
        key.touch(0o600)
        key.write_bytes(base64.b64decode(os.environ["ANDROID_KEYSTORE_BASE64"]))
        for source in sorted([*folder.glob("*.apk"), *folder.glob("*.aab")]):
            target = out / source.name.replace("-unsigned", "")
            if source.suffix == ".apk":
                run(tools / "apksigner", "sign", "--ks", key, "--ks-key-alias", os.environ["ANDROID_KEY_ALIAS"],
                    "--ks-pass", "env:ANDROID_KEYSTORE_PASSWORD", "--key-pass", "env:ANDROID_KEY_PASSWORD",
                    "--out", target, source)
            else:
                shutil.copyfile(source, target)
                run("jarsigner", "-sigalg", "SHA256withRSA", "-digestalg", "SHA-256", "-keystore", key,
                    "-storepass:env", "ANDROID_KEYSTORE_PASSWORD", "-keypass:env", "ANDROID_KEY_PASSWORD",
                    target, os.environ["ANDROID_KEY_ALIAS"], stdout=subprocess.DEVNULL)
    certificate = None if args.preview else config()["release"].get("certificate")
    verify(out, args.package, args.version, args.code, certificate)


def verify(folder, package, version, code, certificate=None):
    """Refuses an APK that is unsigned, debuggable, or not the app and version it says it is."""
    tools, files = build_tools(), sorted([*folder.glob("*.apk"), *folder.glob("*.aab")])
    if not any(file.suffix == ".apk" for file in files):
        fail("There is no APK to check")
    rows, sums = [], []
    for file in files:
        if file.suffix == ".apk":
            signers = output(tools / "apksigner", "verify", "--print-certs", file)
            if certificate and f"certificate SHA-256 digest: {certificate}" not in signers:
                fail(f"{file.name} is not signed with the key that installed copies trust")
            badging = output(tools / "aapt2", "dump", "badging", file)
            wanted = f"package: name='{package}' versionCode='{code}' versionName='{version}'"
            if wanted not in badging:
                fail(f"{file.name} is not {package} {version} ({code})")
            if re.search(r"^application-debuggable", badging, re.MULTILINE):
                fail(f"{file.name} is debuggable")
        else:
            run("jarsigner", "-verify", file, stdout=subprocess.DEVNULL)
        digest = hashlib.sha256(file.read_bytes()).hexdigest()
        sums.append(f"{digest}  {file.name}\n")
        rows.append(f"| `{file.name}` | {file.stat().st_size / 1048576:.1f} MB | `{digest}` |")
    (folder / "SHA256SUMS").write_text("".join(sums), encoding="utf-8")
    table = "\n".join(["| File | Size | SHA-256 |", "|---|---:|---|", *rows])
    (folder / "TABLE.md").write_text(table + "\n", encoding="utf-8")
    summary(table)


def command_verify(args):
    verify(Path(args.folder), args.package, args.version, args.code, config()["release"].get("certificate"))


def command_publish(args):
    """Publishes a folder as a GitHub release. It goes out whole: a draft first, public once every file is up."""
    repo, folder, settings = os.environ["GITHUB_REPOSITORY"], Path(args.folder), config()
    if gh("release", "view", args.tag, "--repo", repo, allow_failure=True) is not None:
        fail(f"{args.tag} already exists; releases are never replaced")
    # Compare with the last release of the same kind, so a stable release lists everything since the last stable one.
    past = api(f"repos/{repo}/releases?per_page=100") or []
    codes = [int(m[1]) for r in past if (m := re.search(r"<!-- version-code: (\d+) -->", r["body"] or ""))]
    if codes and max(codes) >= int(args.code):
        fail(f"Android would refuse this update: version code {args.code} is not above {max(codes)}")
    prerelease = "-" in args.tag
    before = next((r["tag_name"] for r in past if not r["draft"] and VERSION.fullmatch(r["tag_name"].removeprefix("v"))
                   and (prerelease or not r["prerelease"])), None)
    request = ["-X", "POST", "-f", f"tag_name={args.tag}", "-f", f"target_commitish={args.commit}"]
    if before:
        request += ["-f", f"previous_tag_name={before}"]
    generated = api(f"repos/{repo}/releases/generate-notes", *request, allow_failure=True) or {}
    notes = "\n\n".join(part for part in [
        args.notes, generated.get("body"), (folder / "TABLE.md").read_text(encoding="utf-8"),
        f"Built from `{args.commit}` with version code `{args.code}`.\n\n<!-- version-code: {args.code} -->"] if part)
    files = [p for p in sorted(folder.iterdir()) if p.suffix in {".apk", ".aab"} or p.name == "SHA256SUMS"]
    with tempfile.NamedTemporaryFile("w", suffix=".md", encoding="utf-8") as file:
        file.write(notes)
        file.flush()
        flags = ["--prerelease"] if prerelease else []
        gh("release", "create", args.tag, *files, "--repo", repo, "--target", args.commit, "--draft",
           "--title", f"{settings['name']} {args.tag.removeprefix('v')}", "--notes-file", file.name, *flags)
    if args.draft:
        summary(f"### Draft of {args.tag} is ready\n\nPublish it on the releases page.")
    else:
        gh("release", "edit", args.tag, "--repo", repo, "--draft=false")
        summary(f"### [{args.tag}](https://github.com/{repo}/releases/tag/{args.tag}) is out")


# --- From your own machine ------------------------------------------------------------------------------------------


def here():
    url = output("git", "remote", "get-url", "origin", cwd=ROOT)
    match = re.search(r"([\w.-]+)/([\w.-]+?)(?:\.git)?/?$", url)
    if not match:
        fail("The origin remote is not a GitHub repository")
    return match[1], match[2]


def targets(args):
    owner, name = here()
    chosen = FLEET if args.repo == "all" else args.repo.split(",") if args.repo else [name]
    return [f"{owner}/{repo}" for repo in chosen]


def dispatch(repo, workflow, ref, fields):
    """Starts a workflow and finds the run it started."""
    newest = api(f"repos/{repo}/actions/workflows/{workflow}/runs?event=workflow_dispatch&per_page=1")["workflow_runs"]
    last = newest[0]["id"] if newest else 0
    arguments = [part for key, value in fields.items() for part in ("-f", f"inputs[{key}]={value}")]
    gh("api", "-X", "POST", f"repos/{repo}/actions/workflows/{workflow}/dispatches", "-f", f"ref={ref}", *arguments)
    for _ in range(30):
        time.sleep(2)
        runs = api(f"repos/{repo}/actions/workflows/{workflow}/runs?event=workflow_dispatch&per_page=5")["workflow_runs"]
        if started := [r for r in runs if r["id"] > last]:
            return min(started, key=lambda r: r["id"])
    fail(f"{repo} did not start {workflow}")


def follow(runs):
    """Waits for the runs, saying what changed. True when every one passed."""
    seen, good, waiting = {}, True, dict(runs)
    while waiting:
        for repo, number in list(waiting.items()):
            state = api(f"repos/{repo}/actions/runs/{number}")
            mark = state["conclusion"] or state["status"]
            if seen.get(repo) != mark:
                seen[repo] = mark
                print(f"{repo}: {mark}  {state['html_url']}", flush=True)
            if state["status"] == "completed":
                del waiting[repo]
                good &= state["conclusion"] == "success"
        if waiting:
            time.sleep(5)
    return good


def finish(args, runs, download=False):
    if args.no_wait:
        for repo, number in runs.items():
            print(f"{repo}: https://github.com/{repo}/actions/runs/{number}")
        return
    if not follow(runs):
        raise SystemExit(1)
    if download:
        for repo, number in runs.items():
            folder = Path(args.out) / repo.split("/")[1]
            folder.mkdir(parents=True, exist_ok=True)
            gh("run", "download", number, "--repo", repo, "--pattern", "release-*", "--dir", folder)
            for file in sorted(folder.rglob("*.apk")):
                print(file)


def command_test(args):
    branch = args.ref or output("git", "branch", "--show-current", cwd=ROOT) or "main"
    fields = {"force": "true"} if args.force else {}
    finish(args, {repo: dispatch(repo, "ci.yml", branch if args.ref or repo == "/".join(here()) else "main", fields)["id"]
                  for repo in targets(args)})


def command_build(args):
    fields = {"source": args.pr or args.ref or "main", "publish": "false"}
    if args.abis:
        fields["abis"] = args.abis
    if args.bundle:
        fields["bundle"] = "true"
    finish(args, {repo: dispatch(repo, "release.yml", "main", fields)["id"] for repo in targets(args)}, download=True)


def command_release(args):
    repos = targets(args)
    print(f"Releasing {args.version} of {', '.join(repos)} from {args.ref}{' as a draft' if args.draft else ''}.")
    if not args.yes and input("Go ahead? [y/N] ").strip().lower() not in {"y", "yes"}:
        raise SystemExit("Nothing was released.")
    fields = {"source": args.ref, "version": args.version, "publish": "true",
              "draft": str(args.draft).lower(), "notes": args.notes}
    if args.abis:
        fields["abis"] = args.abis
    if args.bundle:
        fields["bundle"] = "true"
    finish(args, {repo: dispatch(repo, "release.yml", "main", fields)["id"] for repo in repos})


def command_status(args):
    for repo in targets(args):
        print(f"\n{repo}")
        for state in api(f"repos/{repo}/actions/runs?per_page=6")["workflow_runs"]:
            print(f"  {state['conclusion'] or state['status']:<12}{state['name']:<20}{state['head_branch'][:32]:<34}"
                  f"{state['html_url']}")
        released = api(f"repos/{repo}/releases?per_page=3") or []
        print("  released: " + (", ".join(r["tag_name"] + (" (draft)" if r["draft"] else "") for r in released) or "nothing yet"))


def command_cost(args):
    if not shutil.which("blacksmith"):
        fail("Install the Blacksmith CLI: curl -fsSL https://get.blacksmith.sh | sh")
    run("blacksmith", "usage", "--since", args.since, "--breakdown-by", "repo,workflow_job", "--format", "table")


def command_doctor(args):
    good = True

    def check(passed, text, remedy=""):
        nonlocal good
        good &= bool(passed)
        print(f"{'ok  ' if passed else 'FIX '}{text}{'' if passed or not remedy else f': {remedy}'}")

    check(shutil.which("gh"), "GitHub CLI", "https://cli.github.com")
    check(gh("api", "user", "--jq", ".login", allow_failure=True), "signed in to GitHub", "gh auth login")
    check(shutil.which("blacksmith"), "Blacksmith CLI", "curl -fsSL https://get.blacksmith.sh | sh")
    mine = Path(__file__).read_bytes()
    for repo in targets(args):
        found = api(f"repos/{repo}/contents/scripts/ship.py", allow_failure=True)
        same = found and base64.b64decode(found["content"]) == mine
        check(same, f"{repo} has this same ship.py on its default branch", "copy it there, they must not drift")
        for workflow in ("ci.yml", "release.yml"):
            state = api(f"repos/{repo}/actions/workflows/{workflow}", allow_failure=True)
            check(state and state["state"] == "active", f"{repo} runs {workflow}", "enable it in the Actions tab")
    raise SystemExit(0 if good else 1)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="command", required=True, metavar="command")

    def command(name, text, fleet=True, waits=False):
        added = commands.add_parser(name, help=text, description=text)
        added.set_defaults(action=globals()[f"command_{name}"])
        if fleet:
            added.add_argument("-R", "--repo", default="", help="repositories by name, or all; this one if left out")
        if waits:
            added.add_argument("--no-wait", action="store_true", help="print the run's address and return")
        return added

    test = command("test", "run CI on a branch", waits=True)
    test.add_argument("--ref", help="the branch; the current one if left out, main in other repositories")
    test.add_argument("--force", action="store_true", help="run everything, from clean, even if these files already passed")

    build = command("build", "make installable APKs and download them", waits=True)
    build.add_argument("--pr", help="a pull request number")
    build.add_argument("--ref", help="a branch, tag or commit; main if left out")
    build.add_argument("--abis", help="for example arm64-v8a or arm64-v8a,x86_64")
    build.add_argument("--bundle", action="store_true", help="also make an Android App Bundle")
    build.add_argument("--out", default="dist", help="where to put the APKs")

    release = command("release", "sign and publish a version", waits=True)
    release.add_argument("version", help="patch, minor, major, beta, or an exact version such as 1.4.0")
    release.add_argument("--ref", default="main", help="a merged commit; the tip of main if left out")
    release.add_argument("--draft", action="store_true", help="leave it as a draft to look over")
    release.add_argument("--notes", default="", help="a few words above the generated notes")
    release.add_argument("--abis", help="for example arm64-v8a,armeabi-v7a; the repository's usual set if left out")
    release.add_argument("--bundle", action="store_true", help="also make an Android App Bundle")
    release.add_argument("-y", "--yes", action="store_true", help="do not ask first")

    command("status", "what is running and what was released")
    command("cost", "what CI cost", fleet=False).add_argument("--since", default="7d")
    command("doctor", "check this machine and the repositories")

    plan = command("plan", "(in CI) which checks do these files still need", fleet=False)
    plan.add_argument("checks", nargs="+")
    plan.add_argument("--force", action="store_true")
    resolve = command("resolve", "(in CI) settle the commit and the version", fleet=False)
    resolve.add_argument("--source", default="main")
    resolve.add_argument("--version", default="")
    resolve.add_argument("--publish", action="store_true")
    for name, text in (("sign", "(in CI) sign and check a folder"), ("verify", "(in CI) check a signed folder")):
        added = command(name, text, fleet=False)
        added.add_argument("folder")
        for option in ("--package", "--version", "--code"):
            added.add_argument(option, required=True)
        if name == "sign":
            added.add_argument("--out", required=True)
            added.add_argument("--preview", action="store_true", help="use the preview key of ship.toml")
    publish = command("publish", "(in CI) publish a signed folder", fleet=False)
    publish.add_argument("folder")
    for option in ("--tag", "--commit", "--code"):
        publish.add_argument(option, required=True)
    publish.add_argument("--notes", default="")
    publish.add_argument("--draft", action="store_true")

    args = parser.parse_args()
    args.action(args)


if __name__ == "__main__":
    main()
