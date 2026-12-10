<div align="center">
  <img src="app/src/main/res/drawable/launcher.png" alt="MusicKioku logo" width="108">
  <h1>MusicKioku Android</h1>
  <p><strong>Native Android port of MusicKioku.</strong></p>
  <p>Original Rust core, native Android interface, and desktop-first feature parity.</p>
  <p>
    <a href="https://github.com/Akai-Sin/MusicKioku-Android/actions/workflows/android.yml"><img src="https://github.com/Akai-Sin/MusicKioku-Android/actions/workflows/android.yml/badge.svg?branch=main" alt="Android APK CI"></a>
    <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0+">
    <img src="https://img.shields.io/badge/Rust-2024-dea584?logo=rust&logoColor=white" alt="Rust">
    <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin and Compose">
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-GPL--3.0-f59e0b" alt="GPL-3.0"></a>
  </p>
  <p>
    <a href="https://github.com/Akai-Sin/MusicKioku">Desktop project</a> ·
    <a href="https://github.com/Akai-Sin/MusicKioku-Android/actions">Test builds</a> ·
    <a href="PARITY.md">Feature parity</a>
  </p>
</div>

---

> **Development preview.** MusicKioku Android is undergoing a desktop-first rewrite. It is not yet feature-equivalent to the desktop application. Builds are for testing, not official releases.

## About

MusicKioku Android brings the original [MusicKioku](https://github.com/Akai-Sin/MusicKioku) desktop application to Android, with the same intended functionality, audio algorithms, settings and visual identity adapted to touchscreens and mobile system integration.

The desktop repository is the sole canonical source and a strictly read-only reference for this port. Android development takes place independently on this repository's `main` branch.

## Features

| Area | Current development scope |
| --- | --- |
| Local playback | Local music library, playlists, queue, shuffle, repeat and playback resumption |
| Audio processing | Original Rust equalizer, limiter, stereo/crossfeed and reverb via JNI |
| AutoMix | Original Rust BPM and transition-duration logic under integration; shared mixer migration pending |
| Audio output | Hi-Res preference, USB DAC capability reporting and mixer diagnostics; bit-perfect output not verified |
| Lyrics | Local LRC and optional LRCLIB lookup; original multi-provider engine pending |
| YouTube Music & Spotify | Experimental catalog and account integration; native online playback pending |
| Interface | Desktop-inspired Compose screens and theme presets; full visual parity pending |
| Extensions & lossless | Original extension engine, FLAC bridge and source resolver planned for porting |

See [PARITY.md](PARITY.md) for the detailed migration checklist. Imported source files and successful builds do not establish functional or audio parity.

## Installation

1. Open [GitHub Actions](https://github.com/Akai-Sin/MusicKioku-Android/actions/workflows/android.yml).
2. Select a successful build from `main`.
3. Download the `MusicKioku-Android` artifact, extract it and install `MusicKioku.apk` on an Android 8.0 (API 26) or newer device.

Test APKs are debug-signed. Different CI signing keys can require reinstalling the application, which removes its local data. There is no official stable Android release yet.

## Building from source

Requirements:

- JDK 17 and Gradle 8.9
- Android SDK platform 35, build tools 35.0.0 and NDK 27.2.12479018
- Rust stable with edition 2024 support and `cargo-ndk`
- Rust targets `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`
- Configured `ANDROID_HOME` and `ANDROID_NDK_HOME`

```sh
git clone https://github.com/Akai-Sin/MusicKioku-Android.git
cd MusicKioku-Android
cargo install cargo-ndk --locked
rustup target add aarch64-linux-android armv7-linux-androideabi x86_64-linux-android
bash scripts/verify-desktop.sh
bash scripts/build-apk.sh
```

The build script runs Rust tests, compiles the JNI library, builds the Android debug APK and verifies its signature. Output: `MusicKioku.apk`. A Windows PowerShell build script is also available in `scripts/`.

## Architecture

- **Rust:** original portable MusicKioku core and audio processing.
- **Kotlin + Jetpack Compose:** native, touch-friendly Android UI and platform integration.
- **JNI:** bridge between the shared Rust logic and Android.
- **Media3:** transitional playback and media-session integration while the original audio engine is ported.

Development rules and the pinned desktop revision are documented in [DESKTOP_PORT.md](DESKTOP_PORT.md) and [AGENTS.md](AGENTS.md). CI verifies the imported desktop source blobs before building.

## Privacy & security

Local files are accessed through Android's Storage Access Framework. Spotify account tokens are stored using Android Keystore encryption. Online searches and optional lyrics lookups communicate with their respective services. No verified bit-perfect playback or complete online-provider parity is claimed. Real-device validation remains necessary.

## License & acknowledgements

Licensed under [GPL-3.0-only](LICENSE). Based on the original [MusicKioku](https://github.com/Akai-Sin/MusicKioku) project. Original upstream authorship and license notices are retained in [UPSTREAM-NOTICE.md](reference/UPSTREAM-NOTICE.md).
