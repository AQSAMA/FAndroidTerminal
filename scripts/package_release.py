#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
import os

from package_build import MAX_VERSION_CODE, ROOT, positive, repo_name, revision, stage_apks, version_name


def main():
    metadata = {
        'repository': repo_name(os.environ['GITHUB_REPOSITORY']),
        'run_id': positive(os.environ['GITHUB_RUN_ID'], 'run id'),
        'commit': revision(ROOT),
        'version_code': positive(os.environ['VERSION_CODE'], 'version code', maximum=MAX_VERSION_CODE),
        'version_name': version_name(os.environ['VERSION_NAME']),
    }
    stage_apks(ROOT, {'production-unsigned.apk': 'app/build/outputs/apk/release/app-release-unsigned.apk'},
               'release.json', metadata, single=True)


if __name__ == '__main__':
    main()
