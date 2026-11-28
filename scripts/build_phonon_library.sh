#!/usr/bin/env bash
# Builds Phonon's native library (libptts_ffi.so) for phones and the emulator, and puts it where
# the WikiNarrator build picks it up.
# Needs Rust (rustup), cargo-ndk (`cargo install cargo-ndk`) and the Android NDK (ANDROID_NDK_HOME).
set -euo pipefail
cd "$(dirname "$0")/.."

PTTS_VERSION=v0.7.1
WORK=build/xn-ptts

[ -d "$WORK" ] || git clone --depth 1 --branch "$PTTS_VERSION" https://github.com/gradium-ai/xn-ptts.git "$WORK"
"$WORK/android/build.sh"
mkdir -p app/src/narrator/jniLibs
cp -r "$WORK/android/jniLibs/." app/src/narrator/jniLibs/
