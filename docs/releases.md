# Preview and Production

## Pull-request checks and artifacts

Android CI checks out the exact PR head, not the generated merge commit. Foundation
runs on main and PR changes; the Android build/check job runs for applicable PR
and manually dispatched changes. Docs-only changes can skip the Android job. If
a base commit cannot be verified, the planner runs the full checks. A maintainer
can request the existing device job with `device-tests` or workflow dispatch.
This runs Android instrumentation in CI; it is not physical-phone testing.

Download `android-build` from the passing CI run. It contains
`bootstrap-debug.apk` (temporary Dev signing), `unsigned-preview.apk` and
`build.json`. Check the built source, run and checksums rather than assuming that
any successful run covers the latest commit. Artifacts expire in 14 days.

## Signed Preview

If enabled with channel secrets, the trusted main-branch publisher accepts a
successful, current, same-repository open PR run. It does not build or execute
PR-supplied code. It verifies archive entries, run metadata and SHA-256, checks
the APK identity and signs with the Preview key. Cross-host download redirects
do not carry the GitHub authorization header. Fork artifacts are not signed
automatically.

A signed APK is published on `preview-pr-N` and linked from a bot comment.
The publisher checks the current source again and confirms the new asset before
changing the tag or removing the previous build. A stale attempt cannot replace
a newer one. An interrupted upload should not remove an already published
asset. Closing a same-repository PR triggers the checkout-free, default-branch
cleanup job for that PR's generated Preview release/tag. Missing channel
secrets leave the CI artifact as the available result. In the original bootstrap
PR, only the Dev artifact was available until the publisher reached main.

The three channels use distinct application IDs: base (Production), `.preview`,
and `.debug`. Android updates in place only for a matching application ID and
signing identity with an acceptable version code. Repeated CI runs have a
temporary Debug key; don't uninstall to fix key mismatch unless you intend
to erase that channel's data.

## Production

Production is a manual main-branch workflow. Provide a version name and an
increasing version code. The default produces a signed workflow artifact only.
Select **publish** only when intentionally making a public release. The signing
job uses the separate Production identity and verifies the version, source,
run and APK checksum. Publication verifies the draft's upload before making
it public, refuses an existing version or draft with the same tag, and requires
a version code higher than prior published Production entries. If publishing
stops with a draft, inspect it as a maintainer; do not rotate keys or rerun blindly.

See [one-time administration](github-setup.md) for channel signing and permissions.
