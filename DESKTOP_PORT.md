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
Phase 1 CI passed on independent main (48494311188). Phase 2 underway: exact desktop Tempo, Mix, Model and Locale sources imported and pinned; desktop BPM estimator now used in the local tail decoder adapter. The Android-only beat-phase offset and heuristic recent fade estimator are removed. Phase 2 CI 48500011841 passed (71 Rust tests and verified APK). Tempo Source is compiled but not yet the live playback engine. Android local cue probes now use Rodio and the extracted desktop tail/intro algorithms; CI pending. The old live PCM approximation and custom intro detector are retired. Shared mixer and tail-silence trimming remain outstanding. Five exact upstream DSP files verified by Git blob IDs; original pitch and AutoMix math extracted unchanged. JNI uses original EQ/reverb/stereo/limiter order. Original 24-band Spectrum is connected to the primary PCM16 path and visible on demand in Now Playing (CI pending). PCM16 stereo adapter and independently buffered crossfade remain limitations. Existing Android-only diagnostics/buffer/preload and approximate online workspaces are transitional, not the specification. No PC files changed.

## Android dependency compatibility
Phase 2 CI 48498253220 failed during fresh Cargo resolution because the desktop's locked serde 1.0.229 was yanked. Android uses serde 1.0.228 for now; no imported desktop Rust module is edited. CI 48500011841 confirmed dependency resolution, 71 Rust tests and APK compilation/signature.

### Local cue adapter
The decoder uses the PC's generic Rodio/Symphonia path and original src/audio.rs cue functions, with Android SAF region bounds and cooperative I/O/time limits. Only known-size seekable local media providers are accepted. Unsupported sources, unknown durations, failed seeks or incomplete tail scans fall back to the selected fixed transition with no invented cue. The desktop mixer still needs to apply trailing silence trim and exact fade/bass/normalization behavior. PC remains read-only.

### Spectrum adapter
The exact original spectrum.rs implementation is unchanged. A foreground Now Playing visualizer requests its 24-band analysis; JNI transports snapshots at up to 20 Hz. It is disabled while paused, hidden or in Hi-Res bypass. It measures decoded PCM, not the DAC. UI placement is provisional until desktop visual parity review.

### Shared PCM mixer migration
CI 48502735305 passed for the local cue and Spectrum adapters. A portable desktop_mixer.rs now contains the original Ramp and Normalize definitions extracted from src/audio.rs, per-source normalization glide, crossfade, 140 Hz bass split and pause ramp, original Tempo, actual Rodio MixerSource and the existing post-mix desktop DSP. This is a Rust-only engine foundation, with host tests for source overlap, stereo, normalization and stopping; not the active Android player yet. Android output, command/queue lifecycle, accurate song clock, seek-tail, gapless gate, tail drain and device verification are pending. No new user-facing controls or normalization estimates are introduced.

### Mixer restart regression
CI 48507698627 compiled the Rust core and ran 81 tests; 80 passed, but `empty_and_stop` failed before APK generation. Rodio 0.22.2 MixerSource advances channel phase even for `None`; the Android stereo pull adapter previously returned after the first missing sample. Render now attempts both stereo channels unconditionally before ending on an incomplete frame, preserving frame alignment for later starts. Retain the original failing test and add regressions for repeated empty pulls, stop/restart, odd output slice length, natural EOF and stereo channel order. No imported desktop file or Rodio code is changed. Fix CI 48559455912 passed: 83 Rust tests and signed debug APK.

### Android float PCM output transport
A thread-confined JNI session opens a duplicated, bounded seekable SAF asset region and runs the PC generic Rodio decoder through DesktopMixer, original Tempo and DSP. At EOF the transport drains the original 2 ms limiter lookahead once. DesktopAudioTrackOutput streams float stereo using nonblocking partial writes, bounded no-progress detection and playback-head drain. Its transport tests passed locally; CI 48563753897 passed (86 Rust tests, PCM transport tests and signed debug APK). It is an internal single-source adapter only: PlaybackService still owns Media3, and no new UI mode is introduced. The next migration must coordinate exclusive audio focus, commands, seek, queue, gapless transitions, actual output route and device testing. Cancellation is cooperative; blocking decoder/provider I/O is not hard-time-bounded. Float transport is not bit-perfect proof.

### Playback controller migration
Internal DesktopPlaybackController serializes one worker-owned decoder and AudioTrack, with latest-request generation cancellation, pause/resume preserving pending PCM and decoder, seek by reopening the local source, and stop/close cleanup. Position is estimated from played frames at fixed 1x minus limiter delay; no claim of exact device latency. Stale reports cannot overwrite a new request. CI 48566492362 passed for the controller and pause/resume transport. MediaSession and exclusive audio-focus integration are still pending; no public alternate mode. Pause currently uses AudioTrack pause/resume rather than the PC 200 ms sample ramp; in-place SeekTail and live Tempo commands are not yet connected.

### MediaSession adapter
DesktopSessionPlayer subclasses Media3 1.5.1 SimpleBasePlayer for the Rust controller. Local queue entries have independent stable IDs (including duplicates), basic playlist edits, repeat, play/pause, seek, stop and position reporting. Focus is acquired for explicit playback only and lost focus/noisy output pauses playback; no unsolicited resume. Initial paused preparation and per-track platform volume are supported. CI 48578505547 passed (86 Rust tests, queue JVM tests and signed APK). The adapter is compiled by the Android build but is not selected by PlaybackService yet: current local and online features must remain available until full DSP/tempo settings, shared mixer transitions, unsupported-source fallback and route lifecycle are ready. No new selectable mode is introduced. This is a sequential local queue adapter, not the PC recommendation engine. Real-device MediaSession and focus behavior are unverified.

### Rust float DSP and Tempo settings
The internal MediaSession bridge now forwards speed and semitone transpose to the original desktop Speed/Tempo, using keep-pitch by default as in PC. Existing EQ/DSP preferences are observed by the controller and applied by the single output worker through JNI; the 24-band Spectrum is connected on demand. No changes to original Rust files. RenderedClock maps desktop Tempo block-end song timestamps to played device frames (including limiter delay); JVM regression tests passed locally. This is approximate within a block/resampler/device buffer, not bit-perfect or a hardware timestamp. The current Android manual limiter switch and platform volume are transitional; provider loudness metadata and desktop volume curve remain to be integrated. Pause/seek ramps and gapless/crossfade of the live adapter are pending. PlaybackService still selects Media3; Rust adapter is not exposed yet. Rust tests and full Android compile pending CI.
