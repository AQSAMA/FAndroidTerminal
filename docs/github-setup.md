# Repository administration

These are one-time actions for an authorized maintainer. Checking in workflows
does not grant repository permissions, create environment secrets or authorize
signing. Inspect the current repository settings before running changes.

## Policies and environments

On an authenticated maintainer machine with `gh`, Git, Python and `keytool`:

```sh
scripts/setup-github.sh AQSAMA/FAndroidTerminal
```

This configures squash merges, branch cleanup, read-only default Actions
permissions, `preview` and `production` environments restricted to `main`, and
main protection for Foundation, Android build/checks and conversation resolution.
It enables signed Preview only after the policies are configured. It does not
enable auto-merge. The zero-approval requirement allows a solo maintainer to
merge a reviewed PR without inventing a second reviewer. Rerun a partially failed
policy setup only after inspecting what succeeded. Keep Production environment
authorizations appropriate to the repository's size.

## Signing identities

Create a distinct Preview and Production PKCS12 identity **only for a channel
with no existing signing configuration**:

```sh
python3 scripts/setup-signing.py preview --backup-dir "$HOME/.local/share/fandroidterminal/signing"
python3 scripts/setup-signing.py production --backup-dir "$HOME/.local/share/fandroidterminal/signing"
```

Each environment needs `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`,
`ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD`. Store them at environment scope,
never in this repo or in PR jobs. The script preserves a private local key and
credentials before uploading secrets; the key is uploaded last. Back those files
up securely. GitHub does not return secret values. If an upload fails, use the
existing private backup to finish it; don't generate a replacement key. Ordinary
CI errors aren't a reason to rotate a signing identity.

Set `PREVIEW_ENABLED=false` to pause automatic signed Preview publishing without
disabling normal CI artifacts. No long-lived personal access token is needed in
normal workflows. See [release behavior and recovery](releases.md).
