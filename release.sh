#!/usr/bin/env bash
# Builds a signed WikiNarrator APK and publishes it as a GitHub release, which the app's updater picks up.
#   ./release.sh 1.0.1 "What changed"
# Needs: gh logged in, the voices and Phonon library in place (see README), and the release key
# settings in ~/.gradle/gradle.properties.
set -euo pipefail
cd "$(dirname "$0")"

VERSION="${1:?usage: ./release.sh X.Y.Z \"release notes\"}"
NOTES="${2:-}"
[[ "$VERSION" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "version must look like 1.2.3"; exit 1; }
grep -q '^WIKINARRATOR_STORE_FILE=' ~/.gradle/gradle.properties || { echo "release key not configured"; exit 1; }
[[ -z "$(git status --porcelain)" ]] || { echo "commit or stash changes first"; exit 1; }
[[ -f app/src/main/assets/narration_phonon/model.q8.gguf ]] || { echo "voices missing: run scripts/fetch_narration_model.sh"; exit 1; }
[[ -f app/src/narrator/jniLibs/arm64-v8a/libptts_ffi.so ]] || { echo "Phonon library missing: run scripts/build_phonon_library.sh"; exit 1; }

# Releases go to the repository this clone pushes to, never to another remote.
REPO=$(git remote get-url origin | sed -E 's#(git@github.com:|https://github.com/)##; s#\.git$##')

echo "VERSION_NAME=$VERSION" > version.properties
# Capped so the build leaves memory for the rest of the computer.
./gradlew -q clean :app:assembleNarratorRelease --no-daemon --no-parallel --max-workers=2 -Dorg.gradle.jvmargs="-Xmx3g -XX:+UseParallelGC"
OUT="app/build/WikiNarrator-v$VERSION.apk"
cp app/build/outputs/apk/narrator/release/app-narrator-release.apk "$OUT"

git add version.properties
git commit -q -m "Release v$VERSION"
git tag "v$VERSION"
git push -q origin HEAD "v$VERSION"
gh release create "v$VERSION" "$OUT" --repo "$REPO" --title "WikiNarrator v$VERSION" --notes "${NOTES:-WikiNarrator v$VERSION}"
echo "Published v$VERSION"
