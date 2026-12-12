#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
command -v gradle >/dev/null || { echo 'Gradle 8.9 required'; exit 1; }
command -v cargo >/dev/null || { echo 'Rust and cargo required'; exit 1; }
: "${ANDROID_HOME:?Set ANDROID_HOME to Android SDK}"
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to installed NDK}"
signer="$(find "$ANDROID_HOME/build-tools" -maxdepth 2 -type f -name apksigner 2>/dev/null | sort -V | tail -1)"
[[ -n "$signer" && -x "$signer" ]] || { echo 'Android build-tools/apksigner required'; exit 1; }
cargo ndk --version >/dev/null
# cargo-ndk supplies the target-specific Clang/sysroot flags to bindgen.
# libclang must be available on the build host, not on the Android device.
(cd core && cargo test --locked && cargo ndk --platform 26 -t arm64-v8a -t armeabi-v7a -t x86_64 -o ../app/src/main/jniLibs build --release --locked)
gradle --no-daemon :app:testDebugUnitTest :app:assembleDebug
"$signer" verify --verbose --print-certs app/build/outputs/apk/debug/app-debug.apk
cp app/build/outputs/apk/debug/app-debug.apk MusicKioku.apk
printf 'Debug APK: %s/MusicKioku.apk\n' "$PWD"
