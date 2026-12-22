#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Generate and protect local backups before uploading a new channel identity."""
import argparse
import base64
import json
import os
from pathlib import Path
import secrets
import stat
import subprocess
import tempfile

from package_build import ROOT, metadata_text, repo_name
from publish_preview import SIGNING_SETTINGS


def configure(channel, repo, backup):
    subprocess.run(['gh', 'auth', 'status'], check=True)
    scope = ['--repo', repo, '--env', channel]
    known = json.loads(subprocess.check_output(['gh', 'secret', 'list', *scope, '--json', 'name'], text=True))
    if any(s['name'] in SIGNING_SETTINGS for s in known):
        raise SystemExit('Signing configuration already exists; refusing to replace an established or partial identity')
    backup.mkdir(parents=True, exist_ok=True, mode=0o700)
    if os.name == 'posix' and stat.S_IMODE(backup.stat().st_mode) & 0o077:
        raise SystemExit('Choose a private backup directory (permissions 0700)')
    key = backup / (channel + '.p12')
    credentials = backup / (channel + '.credentials.json')
    lock = backup / ('.' + channel + '.lock')
    try:
        lock.mkdir(mode=0o700)
    except FileExistsError as error:
        raise SystemExit('A signing backup operation already holds this channel lock; inspect the existing backup first') from error
    try:
        if key.exists() or key.is_symlink() or credentials.exists() or credentials.is_symlink():
            raise SystemExit('Backup already exists. Reuse it manually; do not regenerate an identity.')
        password = secrets.token_urlsafe(48)
        alias = 'fandroidterminal-' + channel
        values = {'ANDROID_KEYSTORE_PASSWORD': password, 'ANDROID_KEY_PASSWORD': password, 'ANDROID_KEY_ALIAS': alias}
        with tempfile.TemporaryDirectory(prefix='.identity-', dir=backup) as directory:
            stage = Path(directory)
            key_file = stage / key.name
            credentials_file = stage / credentials.name
            subprocess.run([
                'keytool', '-genkeypair', '-noprompt', '-storetype', 'PKCS12', '-keystore', str(key_file),
                '-alias', alias, '-keyalg', 'RSA', '-keysize', '3072', '-validity', '10000',
                '-dname', f'CN=FAndroidTerminal {channel}, OU=Android, O=AQSAMA',
                '-storepass:env', 'KEYSTORE_PASSWORD', '-keypass:env', 'KEYSTORE_PASSWORD',
            ], env={**os.environ, 'KEYSTORE_PASSWORD': password}, check=True)
            key_file.chmod(0o600)
            credentials_file.write_text(metadata_text(values), encoding='utf-8')
            credentials_file.chmod(0o600)
            os.link(key_file, key)  # Atomic publication without replacing a concurrently created backup.
            os.link(credentials_file, credentials)
        values['ANDROID_KEYSTORE_BASE64'] = base64.b64encode(key.read_bytes()).decode('ascii')
        # Always publish the identity last, so partial configuration cannot sign an APK.
        try:
            for name, value in values.items():
                subprocess.run(['gh', 'secret', 'set', name, *scope], input=value, text=True, check=True)
        except subprocess.CalledProcessError as error:
            raise SystemExit('Upload incomplete. Reuse the saved backup to finish configuration; do not regenerate a key.') from error
    finally:
        lock.rmdir()
    print(f'{channel} signing uploaded. Private backup: {backup}. Preserve this directory; GitHub cannot return the key.')


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('channel', choices=['preview', 'production'])
    parser.add_argument('--repo', default='AQSAMA/FAndroidTerminal')
    parser.add_argument('--backup-dir', type=Path, required=True, help='Persistent private directory outside this repository')
    args = parser.parse_args()
    backup = args.backup_dir.expanduser().resolve()
    if backup == ROOT or ROOT in backup.parents:
        raise SystemExit('Choose a backup directory outside the repository')
    os.umask(0o077)
    configure(args.channel, repo_name(args.repo), backup)


if __name__ == '__main__':
    main()
