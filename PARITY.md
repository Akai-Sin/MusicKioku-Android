# Desktop parity — migration status

The [desktop-first contract](DESKTOP_PORT.md) supersedes previous Android-specific design decisions. Source pin: `b5ed57c3ec39a1772886c4705c46daccf5cfff2d`. Build success is not functional parity.

| PC feature | Android source preview | Required before parity |
|---|---|---|
| Native home/library/search per provider | Local library; experimental guest YouTube Music native song catalog search and official-app handoff; Spotify OAuth PKCE, native search and read-only liked-song first page (CI built; registered Client ID and live checks pending) | Port authenticated YTM and Spotify API/feeds, likes, playlists, uploads, radio, account-scoped state |
| Player and queue | Media3 service/controller; local playlists, play next, queue append and reorder (CI built); paused queue/position restore and event-driven queue updates (CI built; runtime pending) | Verify real files, FLAC/Opus/AAC/HLS, route changes, headset, notifications, background lifecycle, process death/resume |
| Song Info | Selected media format, buffered position; last configured sink input and anticipated media route, connected device/USB mixer capability report (CI built); AudioTrack configuration and underrun telemetry (CI built) | PCM bit depth and actual output route, latency, source info, accurate buffer/preload and DSP telemetry |
| Shared audio mixer | Original desktop Ramp, Normalize, Tempo and Rodio mixer with post-mix DSP in Rust; 83 Rust tests passed including restart fix; not live Android playback | AudioTrack adapter, command/queue lifecycle, actual clock, seek and gapless handoff, tail drain |
| Android PCM output | Internal single-source Rust decoder/Mixer to float AudioTrack adapter, CI 48563753897 passed (86 Rust tests) | MediaSession/audio focus/queue integration, route recovery, device validation |
| Rust playback control | Internal single-worker controller, local mailbox checks passed; pause/resume, seek-by-reopen and played-frame state adapter (CI 48566492362 passed) | Internal MediaSession, queue, live tempo and desktop pause ramp connected (new pause CI pending); SeekTail and device verification |
| MediaSession bridge | Internal SimpleBasePlayer adapter for Rust controller, stable queue IDs, repeat, audio focus/noisy handling and volume (CI 48578505547 passed); queue JVM checks passed | Service activation, DSP/tempo settings, fallback, gapless/AutoMix, route and real-device tests |
| Native next-source transport | One prepared local decoder, generation-checked cancellation, EOF handoff and scheduled overlap on same Rust mixer/DSP (CI 48584512613 passed) | Internal queue EOF handoff and heard-generation clock passed CI 48586849589; cue-based scheduled overlap connected internally (CI pending); service selection, manual handoff, route recovery and real-device verification |
| Speed/pitch | Original desktop Tempo/Speed connected to internal float output, live speed and semitone transpose; approximate rendered-block song clock (CI 48581990414 passed); Media3 remains main player | Compare with desktop algorithms and audio quality |
| Queue mix | Original desktop Mix and Model imported (CI built); local-only artist, album and library shuffle remain interim | Port diversity/interleave and online recommendation pools, all mix modes, refresh |
| AutoMix/crossfade | Original desktop BPM, tail percentile and lead-skip math via local Rodio decoder probe (CI built); interim dual-player overlap and 140 Hz bass stages | Shared sample-synchronous mixer, actual tail-silence trim, exact fade/bass/normalization and device tests |
| Rust float settings | Internal worker applies existing EQ/reverb/stereo/limiter settings and Spectrum to native mixer (CI 48581990414 passed) | PlaybackService activation, normalization metadata and desktop volume law, real-device validation |
| Bit-perfect and DSP | Original pinned Rust EQ, reverb, stereo/crossfeed and limiter via JNI PCM16 stereo adapter (CI built); original 24-band Rust Spectrum connected to Now Playing (CI built); normal Android mixer, no verified bit-perfect | Android 14+ USB mixer capability reporting (CI built); Hi-Res preferred float sink with app DSP/EQ/crossfade bypass and paused player replacement (CI built); optional exact default USB mixer preference (CI built); actual direct output and bit-perfect verification, reverb/crossfeed |
| Lossless bridge | Library export of explicitly authorized direct HTTPS FLAC, preserving original bytes and checking the mandatory STREAMINFO header and transfer length | Provider and extension resolution, raw FLAC preference with segmented DASH fallback, metadata and download library integration |
| Adaptive buffer and next-track preload | Three selectable Media3 load-control profiles, underrun-based manual recommendation (CI built); optional whole-file local RAM preload shared by primary and crossfade data sources (CI built) | Verify preload timing on device; partial/large-file and authorized online preload, source resolver |
| Lyrics | LRC file import, line sync and user-initiated LRCLIB cached lookup (not runtime-verified) | Provider fallback, word timings, translations/romanization and theme matching |
| Extensions | Not implemented | Review and port desktop runtime, sandbox, permissions, repository integrity, Android browser authentication |
| Vault | Spotify tokens and pending PKCE state encrypted using Android Keystore AES-GCM | Android Keystore-backed session encryption and consent, migration, logout and revocation |
| Themes/branding | 30 desktop preset static palettes, dark layout based on supplied PC screenshots, desktop icon synchronized from the current PC repository | Verify all current MusicKioku assets, port all theme-specific artwork effects, animation and layouts, responsive desktop-equivalent layouts and accessibility |
| Listen Together, scrobble, remote, casts, video, SponsorBlock, localization, recognition and other integrations | Not implemented | Audit and port each module, replace Windows-only features with Android equivalents where possible |
| Desktop hotkeys/tray/Mica/Acrylic/Windows credential manager | Not applicable directly | Map to platform equivalents; document OS constraints |

**Acceptance:** APK must be built and signed (debug for initial test), installed on Android, compared with PC feature by feature, and tested for audio fidelity on supported hardware. Do not represent an unsupported hardware route as bit-perfect. Do not publish an official release before user review.

| Shuffle | Original desktop artist/album dithered shuffle extracted; UID-based queue reorder/restore, JNI and MediaSession flag (CI 48592604312 passed) | Provider metadata, explicit filter, smart-shuffle recommendations and device integration |

| Seek fade | Original Meter SeekTail and 10 ms replacement-decoder overlap plus generation-checked JNI primitive (CI pending) | Worker command integration, sink flush/rebase, in-place seek dispatch, device validation |

| Seek | PC SeekTail replacement CI 48599583502 passed; internal seek mailbox, sink flush and generation clock rebase (CI 48603317609 passed) | Device verification, near-EOF/overlapping handoff recovery, manual transition and service activation |

| Manual track transition | Internal worker mailbox, PC-style fade/quick cut, retained or flushed AudioTrack buffer and heard-generation handoff (CI 48613559360 passed) | Older outgoing PC multi-source quick ramp, manual lead probe, source fallback and device/service verification |

| Source compatibility | Shared URI policy and independent native decoder/seek preflight, bounded file region, backend decision tests (CI pending) | Integrate service routing, exclusive ownership and recoverable runtime fallback; device verification |

| PlaybackService backend | Guarded automatic paused local Rust activation with positive probe, worker-exit barrier, paused Media3 fallback (CI 48621091591 passed) | Immediate first-play routing, other buffer modes, shuffle restore across backend, device/route/FGS validation |

| Audio route recovery | Worker actual-route sampling, known-route removal/noisy stop, bounded paused retry on dead output or stall (CI 48624461621 passed) | Android device, Bluetooth/USB and FGS verification; immediate first-play native routing |

| Native playback lifecycle | Guarded early live handoff with revision-scoped preflight, current-position capture and bounded partial wake lock (CI pending) | Zero-PCM initial native routing, real-device handoff/focus/FGS, all buffer profiles and shuffle restore |

| Native startup routing | Startup-only buffer eligibility and per-selection playback latch; no intentional live handoff (CI 48632371170 passed) | Exclusive pre-Play barrier, background/focus/device validation, shuffle order preservation |

| Backend queue transfer | Canonical queue, selected slot and validated shuffle permutation across Rust/Media3 and output changes (CI 48635722959 passed) | Persistent snapshot order, real-device controller and timeline verification |

| Persistent queue | Canonical IDs and validated shuffle permutation in bounded local snapshot, duplicate-slot remapping and missing-file recovery (CI 48639000409 passed) | Real-device process death, legacy shuffle permutation unavailable, queue cap 1,000 |

| Raw PCM bypass | Internal checked native decoder transport, unchanged decoded stereo float samples, native sample rate and exact USB float profile policy (CI 48641992144 passed) | Raw AudioTrack lifecycle, integer precision, profile ownership, actual device bit-perfect verification and service selection |

| Raw PCM output | Worker-only AudioTrack, process-wide native lease, strict USB float profile ownership, route guard and played-frame clock (CI 48649102882 passed) | Service selection, route/device verification, format-change and seek integration, integer precision |

| Raw PCM service integration | Hi-Res/Balanced explicit USB float profile, native preflight, shared MediaSession queue, guarded worker and paused Media3 fallback (CI 48654391649 passed) | Real Android 14+ DAC profile support, actual output verification, sample-rate transitions, raw seek and background device validation |

| Raw PCM lifecycle | Release-on-pause with heard position, serialized reopen on resume/seek/track change and stale-request protection (CI 48657989978 passed) | Android USB lease release, physical rate changes and exact output verification; raw gapless not implemented |

| Phase 3 range buffer | Original PC block geometry and FLAC STREAMINFO parser; bounded Android range claim/read/seek/cancel adapter (CI 48669668745 passed) | HTTP range validation and producer, segmented DASH/HLS, decoder integration, lossless playback and device verification |

| HTTP range producer | Strict HTTPS 206/ETag/length validation, four Android workers, desktop backoff and bounded JNI handles (CI 48676140917 passed) | Native reader/decoder integration, real network/Android cancellation, broader server compatibility and segmented formats |

| Direct FLAC range decoder | Checked RangeReader, original desktop lossless builder configuration, metadata guard, error latch and internal DSP mixer JNI start (CI pending) | Real progressive network decode, online seek/cancel lifecycle, Raw PCM, DASH/HLS/Opus, PlaybackService selection |

| Online FLAC preload ceiling | Desktop 256 MiB per-stream full preload and 40 MiB ordinary streaming window; one next track, optional full preload suppressed on Android low-RAM devices ([CI #73 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48816076000), `32f104e`) | Real network/device RAM pressure and gapless playback validation; segmented formats and broader provider integration |

### Current Phase 3 handoff

Baseline [Android APK #74](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48842238543) succeeded for `ca821a8f99adb66cf75223ac6a34b6ac2e4eee9d`. [Artifact containing MusicKioku.apk](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48842238543/artifacts/16554607949).

DASH FLAC, HLS AAC and WebM/Ogg Opus are connected to the existing HTTPS Rust DSP path for explicitly declared direct sources. [Android APK #75](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48847735622) passed on `9e715dd048e56e8bb4811d0cbb89acf6f629f97f`, including 145 Rust tests, Kotlin checks and APK signature verification. [Artifact containing MusicKioku.apk](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48847735622/artifacts/16555359790).

This completes the confirmed Phase 3 handoff. Physical-device playback, behaviour under network stalls and RAM validation remain deferred.

| Phase 4 queue mix adapter | Original desktop diversity_interleave exposed to bounded Kotlin metadata pools, CI pending | Connect existing local and authorized provider candidate pools, live queue and refresh semantics; device checks |

| Local queue mix integration | Artist/Album local pools ranked through original Rust algorithm, bounded 30/35 results; guarded Up Next replacement, CI pending | Provider pools, mood/genre/AI mix, refresh and actual device validation |

| Local queue mix refresh | Explicitly repeats the selected local mix using the current track and the same stale-queue checks ([CI #95 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48931620413), `7312e84`) | Desktop queue/history semantics, provider modes, autoplay and device validation |

| Provider search pools | Guest YouTube uses radio and validated artist/album pages. The Home feed supplies the song shelves for Smart Mix alongside radio and artist search. OAuth Spotify Artist and Album mixes use authorized album metadata, artist release pages and the existing search scope. Both retain original Rust mix ordering where the desktop does and open results in official services. | Playlist pools, account-specific radio, authorized native playback and refresh; live OAuth and device validation |

| Spotify discovery subset | OAuth Similar and Smart Mix use search, artist release and optional liked tracks through original Rust mixer (CI pending) | Actual Spotify station, related artists, Home and playlist pools unavailable in current adapter; native playback and refresh still pending |

| Guest playlist browser | Public YouTube Home playlists, ordered metadata and bounded explicit paging; CI pending | Account library, playlist edits, Spotify playlist scopes, authorized playback and real API validation |

| Spotify playlist library | Official read-only OAuth playlist listing and item browsing, bounded paging and duplicate entries; CI pending | Live scope consent, account eligibility, playlist edits and native playback; no bypass for restricted playlists |

| Spotify account library paging | Read-only saved songs and saved albums with explicit 20-item pages, refresh and official-service links; CI pending | Full desktop account parity, YouTube signed-in library, account edits, live OAuth and native playback |

| YouTube authorized account transport | Official read-only Data API adapter and offline request/parser fixtures (CI pending) | Google OAuth registration and consent, account UI and live validation; not full Music-specific library parity |

| YouTube OAuth authorization | Explicit Google Identity Services read-only consent and memory-only token; account playlists, liked videos and playlist items have explicit paging ([CI #93 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48929598955), `11686d3`) | Registered Android OAuth signing identity, live consent and provider validation, full Music library parity |

| Provider mix refresh preview | Explicit same-mode metadata refresh/retry, generation-checked and last successful results retained on failure; CI pending | Actual provider queue replacement, autoplay, signed-in recommendation parity and device validation |

| Provider source resolver — local branch | Explicit provider ID to current authorized library file/declared direct media binding; Source chooser and existing playback pipeline ([CI #98 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48942006168)) | Desktop saved-download index, approved extension resolver, automatic queue source resolution, device tests; no raw catalog stream extraction |

| Extensions package preview | SAF desktop manifest ZIP inspection, bounded intake and path validation ([CI #99 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48946378742)) | Rust QuickJS runtime, permission/consent, verified installer/store, host API, secure persistence and source integration |

| Disabled extension archive installation | Explicitly confirmed private ZIP storage, SHA-256 and manifest revalidation, atomic publish, duplicate ID rejection, verify/remove UI ([CI #100 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48951671705)) | Publisher trust/signatures, QuickJS sandbox, host permissions, activation, store and authorized source integration |

| Rust QuickJS foundation | Pinned desktop engine, fresh bounded host-free VM; all 153 host Rust tests passed in [CI #101](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48952813843), including five VM fixtures. Android ARM64 failed due to absent generated bindings; Android-only bindgen correction passed [CI #102](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48953920613) (153 Rust tests, all three Android ABIs, Gradle unit tests and APK verification). | Lockfile synchronization, process isolation, permissions, activation and original host API |

| Isolated extension process foundation | Non-exported isolated service, fixed host-free JNI probe, distinct UID and denied internet permission check, bounded client wait and unbind ([CI #103 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48957809157)) | Device/instrumentation verification, isolated worker lifecycle and capability protocol for untrusted scripts, host API and activation |

| Extension capability consent and dependency lock | Exact CI-resolved Cargo.lock, --locked builds, explicit hash-bound inactive audio.source approval and revocation ([CI #104 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48962315456)) | Runtime enforcement, worker protocol, Android isolation validation, network/storage permissions, store and authorized sources |

| Extension worker protocol foundation | Versioned nonce-correlated fixed diagnostic, Binder UID check, single-flight client, cancellation and stale-reply guard ([CI #105 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48963584314)) | Actual device IPC validation, capability-bound script input, native job cancellation, host permissions and activation |

| Capability-bound request preparation | Current archive/consent revalidation, exact manifest entry bytes, archive and script hashes, fresh nonce, bounded immutable host-only request ([CI #106 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48971759057)) | Revocation-aware dispatch and result gate, isolated JNI/IPC execution, desktop hook registration, device validation and host API |

| Isolated entry script registration | Explicit approved-package one-shot check, script hash and bounded IPC, host-free provide/onProvide subset and boolean result ([CI #107 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48995948856)) | Android device verification, atomic revocation/lifecycle, actual hook invocation, full host API, storage and source resolver integration |

| Synthetic hook invocation and consent generation | Fixed synthetic track, bounded synchronous hook test with output discarded, digest/nonce guarded isolated IPC, invalidated leases on consent changes ([CI #108 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48997289437)) | Real-device IPC verification, hard worker cancellation, typed authorized source result, host API, storage, activation and store |

| Typed extension source result foundation | Offline strict bounded direct FLAC/Opus candidate parser and exact confirmed library match ([CI #109 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48998903919)) | Worker result transport, DNS/redirect/content verification, expiry enforcement, cancellation, host permissions, store and playback integration |

| Bounded diagnostic result transport | Synthetic UTF-8 result up to 64 KiB through correlated IPC, typed host validation, consent recheck, discarded result and client cancellation ([CI #110 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/49000652886)) | Native cancellation signal, device validation, actual source integration, expiry/network verification, storage and host API |

| Cooperative native cancellation | Session/UID-owned control messages on separate looper, native monotonic job token and atomic interrupt flag, lifecycle cleanup, stale-reply suppression ([CI #111 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/49008758716)) | Android device validation, hard termination and active revocation signaling, storage capability, host API and source integration |

| Private extension storage foundation | Host-only digest-scoped JSON key/value store, separate inactive storage consent, bounded atomic persistence and clear/remove UI ([CI #112 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/49012484510)) | JavaScript storage bindings, staged IPC changes and revocation-aware commits, Android device tests, host API, store and playback |

| Optional JavaScript storage binding | Approved synthetic invocation only, private staged storage map, bounded framed output, original consent lease and snapshot/revision-checked atomic commit ([CI #113 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/49016480297)) | Actual Android IPC validation, late cancellation boundary, scoped settings and host APIs, store, source activation |

| Manifest-defined settings foundation | Verified package definitions, toggle/choice/text/number editor and separate digest-scoped atomic persistence ([CI #114 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/49021863259)) | Approved settings JS snapshot, secret handling, button events, script writes, Android device validation, host API, store and source activation |

| Read-only JavaScript settings binding | Per-test explicit opt-in, verified ordinary values only, bounded configuration snapshot, independent read-only get/getAll and consent invalidation ([CI #115 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/49057383507)) | Secret handling, settings.set, button events, actual Android IPC, network host APIs, store and playback activation |

| Staged JavaScript settings write | Explicit per-test set permission, declared ordinary scalar values, original editor revision and consent-checked atomic commit ([CI #116 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/49059890200)) | Settings events, secret fields, storage+settings transaction design, actual Android IPC, host API and playback |

| Settings and button event diagnostics | Explicit confirmed saved setting/button event, bounded on/off listener dispatch with read-only ordinary settings and no writes, correlated isolated result ([CI #117 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/49062769137)) | Automatic lifecycle events, async events, secure secrets, Android IPC validation, host API and playback |

| Encrypted extension secret vault | Host-only AES-256-GCM per-digest Keystore key, masked input, declared-field validation, encrypted atomic persistence and deletion ([CI #118 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/49204350675)) | Android Keystore device validation, scoped secret-use broker (no raw IPC), host API, store and playback |

| Bounded pure host utilities | Query/Base64/raw codecs, invocation-local status and discarded log/console compatibility in isolated VM ([CI #119 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/49205963009)) | Hash/HMAC, real host log/status delivery, permission-scoped network broker, store, device validation and playback |

| Pure digest and HMAC utilities | Pinned RustCrypto MD5/SHA-1/SHA-256/HMAC-SHA256 UTF-8 utilities, bounded input/call quota, no host credentials; [CI #120 failed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/49218293763) (QuickJS IntoArgs arity, not dependency resolution); private callback-object fix ([CI #121 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/49228793478)) | Locked dependency/build validation, scoped status/log delivery, network broker, store and playback |

| Content-free status/log diagnostics | Bounded log count and final status presence through correlated invoke result, fixed host summary only ([CI #122 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/49239170479)) | Full text log/status parity intentionally deferred, HTTP broker policy, device IPC, store and playback |

| HTTP broker offline security policy | Exact HTTPS host scope, GET/HEAD and safe headers, bounded requests, IPv4 resolver-answer checks, digest-bound consent key ([CI #123 passed](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/49265129324)) | Explicit host consent, pinned TLS transport, actual DNS/peer verification, cancellation, response/batch limits, worker HTTP bindings, IPv6, device validation |

| HTTPS host consent management | Explicit manual exact-host grants (max eight), digest/audio-bound private records and epoch invalidation on grant/revoke; CI pending | Pinned TLS/DNS transport, cancellation, response/batch limits, worker HTTP binding, actual device/IPC validation |
