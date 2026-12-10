# Desktop parity checklist

| PC feature | Android source preview | Required before parity |
|---|---|---|
| Native home/library/search per provider | Local library; experimental guest YouTube Music native song catalog search and official-app handoff; Spotify OAuth PKCE, native search and read-only liked-song first page (CI built; registered Client ID and live checks pending) | Port authenticated YTM and Spotify API/feeds, likes, playlists, uploads, radio, account-scoped state |
| Player and queue | Media3 service/controller; local playlists, play next, queue append and reorder (CI built); paused queue/position restore and event-driven queue updates (CI built; runtime pending) | Verify real files, FLAC/Opus/AAC/HLS, route changes, headset, notifications, background lifecycle, process death/resume |
| Song Info | Selected media format, buffered position; last configured sink input and anticipated media route, connected device/USB mixer capability report (CI built) | PCM bit depth and actual output route, latency, source info, accurate buffer/preload and DSP telemetry |
| Speed/pitch | Media3 playback parameters with optional Rust pitch calculation | Compare with desktop algorithms and audio quality |
| Queue mix | Local-only artist, album and library shuffle | Port diversity/interleave and online recommendation pools, all mix modes, refresh |
| AutoMix/crossfade | Experimental local two-player crossfade, 1–12 s (CI built); optional live PCM RMS/BPM/decay analysis and Rust JNI duration policy (CI built); optional local intro-silence probe and safer handoff cancellation (CI built); experimental independent 140 Hz bass-swap PCM stages (CI built); optional timestamped local beat-cue estimation and bounded handoff correction (CI built) | Verify estimated beat phase; sample-synchronous mixing, audio route/focus and handoff tests |
| Bit-perfect and DSP | 10-band desktop curve/preset UI mapped to device-session Android Equalizer (CI built); stereo PCM16 preamp, balance and sample-peak limiter (CI built); 2 ms lookahead with EOS drain (CI built); normal Android mixer, no verified bit-perfect | Android 14+ USB mixer capability reporting (CI built); Hi-Res preferred float sink with app DSP/EQ/crossfade bypass and paused player replacement (CI pending); actual mixer selection/direct verification, reverb/crossfeed |
| Lossless bridge | Not implemented | Port supported adapters, validated format and lawful download/export, priority and source switching |
| Adaptive buffer and next-track preload | Media3 normal playback buffer only | Implement bounded preloading/invalidation and source resolver |
| Lyrics | LRC file import, line sync and user-initiated LRCLIB cached lookup (not runtime-verified) | Provider fallback, word timings, translations/romanization and theme matching |
| Extensions | Not implemented | Review and port desktop runtime, sandbox, permissions, repository integrity, Android browser authentication |
| Vault | Spotify tokens and pending PKCE state encrypted using Android Keystore AES-GCM | Android Keystore-backed session encryption and consent, migration, logout and revocation |
| Themes/branding | 30 desktop preset static palettes, dark layout based on supplied PC screenshots, desktop icon synchronized from the current PC repository | Verify all current MusicKioku assets, port all theme-specific artwork effects, animation and layouts, responsive desktop-equivalent layouts and accessibility |
| Listen Together, scrobble, remote, casts, video, SponsorBlock, localization, recognition and other integrations | Not implemented | Audit and port each module, replace Windows-only features with Android equivalents where possible |
| Desktop hotkeys/tray/Mica/Acrylic/Windows credential manager | Not applicable directly | Map to platform equivalents; document OS constraints |

**Acceptance:** APK must be built and signed (debug for initial test), installed on Android, compared with PC feature by feature, and tested for audio fidelity on supported hardware. Do not represent an unsupported hardware route as bit-perfect. Do not publish an official release before user review.
