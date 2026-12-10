# Desktop-first port contract

Canonical source: https://github.com/Akai-Sin/MusicKioku
Pinned reference: b5ed57c3ec39a1772886c4705c46daccf5cfff2d

The desktop behavior, defaults, algorithms, settings and visual identity are the source of truth. This Android repository is a platform port, not a separate feature design. No Android-only feature or changed algorithm is to be added without a documented platform requirement or explicit user approval. The desktop repository is strictly READ-ONLY and is the sole canonical source. Never modify its source, refs, commits, releases, workflows, issues, metadata, permissions, or settings. All development and fixes belong exclusively to the Android repository's main branch. This rule is permanent for the Android port.

## Architecture
- Rust edition 2024 for portable desktop domain logic, DSP, mixer, decode, stream/cache, provider, lyrics and extension logic.
- Native Kotlin/Compose for responsive Android UI, gestures, media session, notifications, SAF, Android Keystore, permissions and lifecycle.
- JNI is a narrow transport boundary; no alternative DSP algorithm in Kotlin.
- The desktop UI is the visual and behavioral specification, adapted to touch, portrait/landscape and Android system insets.
- Media3 remains an interim decoder/transport adapter until a desktop-equivalent shared mixer/output path passes tests. Do not claim exact sample parity through PCM16 or verified bit-perfect hardware.
- Port incrementally, keeping the previous installable build and Git history. CI must verify pinned upstream bytes, run upstream Rust unit tests and build the APK. Device tests are required before parity claims.

## Migration order
1. Import original portable audio modules and route existing PCM through Rust. Remove replacement platform EQ and Kotlin limiter/preamp. Preserve settings compatible with desktop; retire Android-only preamp.
2. Port desktop mixer, normalization, tempo, crossfade/AutoMix, spectrum, decoding and output; retire interim dual-player and approximate beat policies.
3. Port desktop stream/cache, 256 MiB full-preload and large-file partial semantics with platform resource limits only if documented. Implement source resolver and authorized lossless adapters.
4. Port model, queue, provider, library, lyrics, extension runtime/store, account and other integration modules with platform adapters and policy-compatible access.
5. Rebuild Compose screens against the desktop source and assets, maintaining features and behavior; Android navigation/lifecycle/permissions are platform adaptations.
6. Compare each module with desktop test fixtures, real-device playback and screen review. No official release before acceptance.

## Current state
Phase 1 CI passed on independent main (48494311188). Phase 2 underway: exact desktop Tempo, Mix, Model and Locale sources imported and pinned; desktop BPM estimator wired into the live Android PCM collector. The Android-only beat-phase offset and heuristic recent fade estimator are removed. Tempo Source is imported, but its Phase 2 build has not passed yet and it is not connected to playback; real tail scan and shared mixer are still outstanding. Five exact upstream DSP files verified by Git blob IDs; original pitch and AutoMix math extracted unchanged. JNI uses original EQ/reverb/stereo/limiter order. Spectrum imported but not yet connected. PCM16 stereo adapter and independently buffered crossfade remain limitations. Existing Android-only diagnostics/buffer/preload and approximate online workspaces are transitional, not the specification. No PC files changed.

## Android dependency compatibility
Phase 2 CI 48498253220 failed during fresh Cargo resolution because the desktop's locked serde 1.0.229 was yanked. Android uses serde 1.0.228 for now; no imported desktop Rust module is edited. New CI must confirm dependency resolution, upstream unit tests and APK compilation.
