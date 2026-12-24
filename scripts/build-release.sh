#!/usr/bin/env bash
# Builds what .github/workflows/release.yml signs. It runs in the checked-out source, which may be an older commit than
# this file, and leaves its APK in out/unsigned. The workflow says what to build: NAME, VERSION, CODE, PULL, PREVIEW,
# ABIS and BUNDLE.
set -euo pipefail
[ -z "$ABIS" ] || { echo '::error::Every APK here holds arm64-v8a and x86_64; leave abis empty.'; exit 1; }
export VERSION_NAME="$VERSION" VERSION_CODE="$CODE" BUILD_COMMIT BUILD_PR="$PULL"
BUILD_COMMIT="$(git rev-parse HEAD)"
package=io.github.aqsama.fandroidterminal
version="$VERSION"
bash scripts/bootstrap.sh
rm -rf app/build/outputs out
mkdir -p out/unsigned
if [ "$PREVIEW" = true ]; then
  [ "$BUNDLE" != true ] || { echo '::error::Only merged commits are made into a bundle.'; exit 1; }
  # Android CI numbers its previews by run. One made by hand takes the newest number, so the next still updates it.
  VERSION_CODE=$((1000 + $(gh api "repos/$GITHUB_REPOSITORY/actions/workflows/ci.yml/runs?per_page=1" --jq '.workflow_runs[0].run_number')))
  package="$package.preview"
  version="$VERSION-preview"
  # The tokens end here: nothing of the source needs one.
  env -u GH_TOKEN ./gradlew :app:assemblePreview --console=plain
  cp app/build/outputs/apk/preview/app-preview-unsigned.apk "out/unsigned/$NAME.apk"
else
  tasks=(:core:runtime:testDebugUnitTest :app:lintRelease :app:assembleRelease)
  [ "$BUNDLE" != true ] || tasks+=(:app:bundleRelease)
  env -u GH_TOKEN ./gradlew "${tasks[@]}" --console=plain
  cp app/build/outputs/apk/release/app-release-unsigned.apk "out/unsigned/$NAME.apk"
  [ "$BUNDLE" != true ] || cp app/build/outputs/bundle/release/*.aab "out/unsigned/$NAME.aab"
fi
mapping="$(find app/build/outputs/mapping -name mapping.txt 2>/dev/null | head -n 1 || true)"
[ -z "$mapping" ] || cp "$mapping" out/mapping.txt
{
  echo "package=$package"
  echo "version=$version"
  echo "code=$VERSION_CODE"
} >> "$GITHUB_OUTPUT"
