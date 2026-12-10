# MusicKioku Android

**Desktop-first rewrite in progress.** See [DESKTOP_PORT.md](DESKTOP_PORT.md) for the canonical desktop revision and migration rules. Previous Android implementations described below are historical and may be replaced by upstream Rust code.


**Bản Android đang phát triển, chưa ngang tính năng PC. APK debug đầu tiên đã build và xác minh chữ ký trong [GitHub Actions](https://github.com/Akai-Sin/MusicKioku-Android/actions/runs/48467767767); chưa kiểm thử trên emulator hoặc điện thoại.**

Định hướng từ Research: Kotlin + Jetpack Compose + AndroidX Media3, kết hợp Rust qua JNI. Giao diện đen, chuyển workspace YouTube/Spotify và thanh phát nhạc phía dưới dựa trên ảnh tham chiếu desktop. Sidebar chỉ dùng với màn hình rộng. Biểu tượng được đồng bộ từ `assets/icon/icon.png` của MusicKioku PC khi nhập repo Android. `reference/` chứa ảnh và thông tin nguồn dùng để đối chiếu.

Nguồn desktop: gói YTM RS.zip, snapshot ghi trong ZIP `66bcf848ac3ff9e920714b3420e4ccb6189a7f5c`; README hiện tại của Akai-Sin/MusicKioku đã được đối chiếu qua GitHub chỉ đọc, nhưng không tải được toàn bộ repo mới. Rust BPM/transition helpers và pitch ratio được tách từ desktop; chỉ pitch ratio được nối vào player Android. Lõi API/extension/DSP desktop chưa port. GPL-3.0-only; giữ thông báo nguồn và giấy phép.

## Phạm vi đã viết (chưa kiểm chứng trên Android)

- Import file nhạc qua Storage Access Framework, lưu danh sách URI và quyền đọc, đọc title/artist; nhập URL HTTPS trực tiếp của nội dung được phép truy cập.
- Library, tìm kiếm cục bộ, liked songs; phát danh sách, seek, shuffle, repeat, previous/next, xem và xóa bài chờ trong queue.
- PlaybackService và MediaController dựa trên Media3, audio focus, media notification theo MediaSessionService.
- Import LRC riêng cho từng bài, parse timestamp nhiều thẻ và offset, tô sáng dòng đang phát, nhấn vào dòng để seek.
- Playback speed/pitch, JNI tùy chọn (Kotlin fallback), Song Info lấy thông tin track từ Media3 và thời điểm buffer.
- Bảng màu tĩnh từ 30 preset desktop (accent, nền, màu chữ phụ và bán kính): lưu lựa chọn; chưa port shader, font, hiệu ứng động hoặc bố cục riêng của từng theme. Giữ preset gốc trong `reference/theme-presets/`.
- Local Mix: cùng nghệ sĩ, cùng album + nghệ sĩ, hoặc shuffle thư viện; tránh trùng ID, giữ bài hiện tại và chỉ thay hàng đợi sau bài đang phát. Không phải AI Mix hoặc đề xuất online. Metadata album được lưu khi import mới.
- YouTube guest catalog search (experimental, no sign-in); Spotify experimental OAuth PKCE and Web API catalog/liked-song reads (requires registered Client ID). Neither has native online playback yet. No passwords or imported account cookies.

## Build thử nghiệm trên máy có SDK

Thiết lập JDK 17, Gradle 8.9, Android SDK platform 35/build tools tương thích, Android NDK 27.x; cài Rust stable hỗ trợ edition 2024, cargo-ndk (`cargo install cargo-ndk`) và targets `aarch64-linux-android`, `armv7-linux-androideabi`, `x86_64-linux-android`. Đặt `ANDROID_HOME` và `ANDROID_NDK_HOME`. Từ thư mục project chạy trên Linux/macOS hoặc môi trường shell tương thích đã cài đầy đủ SDK:

```sh
./scripts/build-apk.sh
```

Windows PowerShell: `powershell -ExecutionPolicy RemoteSigned -File .\scripts\build-apk.ps1` (chạy trong thư mục project).

Script chạy unit test Rust, build JNI cho arm64-v8a/armeabi-v7a/x86_64 và yêu cầu Gradle build debug APK, kiểm tra chữ ký APK bằng apksigner. Chỉ nếu build và xác minh thành công sẽ copy ra `MusicKioku.apk`. Chưa chạy PowerShell script trên Windows. Có thể mở project bằng Android Studio và chạy `gradle :app:assembleDebug` để thử Kotlin fallback nếu chưa build JNI. Không có Gradle wrapper trong gói vì môi trường offline không tải được; dependency versions được pin; lần CI đầu tiên đã build thành công. Không có key release; APK debug chỉ dùng để kiểm thử, chưa phải bản phát hành chính thức.

## Kết quả kiểm tra trong môi trường tạo file

- Kotlin/JVM: 4 nhóm assertion parser LRC và 10 assertion bảng màu/local mix pass (`./scripts/test-jvm.sh`); NativeCore compile JVM, tên JNI method xác nhận bằng javap.
- Manifest và styles XML parse được, shell script qua bash -n.
- Rà lỗi cú pháp bằng Kotlin compiler không có Android classpath: không thấy lỗi parser được lọc; không phải compile Android thành công.
- Build script được chạy lại và dừng vì không có Gradle; tải trực tiếp Gradle 8.9 cũng thất bại; SDK, NDK, rustc/cargo cũng thiếu và DNS/network đến các host tải công cụ không khả dụng. Không có thiết bị Android/emulator kết nối. Các giới hạn trên áp dụng môi trường tạo ZIP ban đầu. GitHub Actions sau đó đã chạy 14 kiểm tra Kotlin/JVM, 2 unit test Rust, build APK và xác minh chữ ký v2 thành công.

## Trước khi nghiệm thu ngang bản PC

Xem `PARITY.md`. Không phát hành APK chính thức khi chưa hoàn thành các mục này, kiểm thử thiết bị thật và xác minh giấy phép các thành phần bổ sung.

## Repository

Mã nguồn Android phát triển độc lập tại `Akai-Sin/MusicKioku-Android`. Không chỉnh sửa repo PC. GitHub Actions sẽ cung cấp APK debug khi build và xác minh chữ ký thành công.

## Online lyrics

Now Playing includes an explicit LRCLIB lookup. With consent, it sends only track title, artist, album and duration to LRCLIB over HTTPS; no account credentials or local paths. Valid synced lyrics are cached locally. Android build and runtime verification remain required.

## Local playlists and queue

Create/delete named playlists, add library tracks without duplicate IDs, remove playlist entries without deleting audio files, play or shuffle a playlist, play next, append and reorder queued upcoming tracks. Playlist model: 11 JVM checks passed in CI; Android UI and persistence still require device testing. CI debug APKs can have different signing keys between runs, so an update may require uninstalling the previous test build (which clears local data).

## Playback resumption and stream information

The service checkpoints up to 1,000 queue entries around the current track, position, repeat, shuffle toggle, speed and pitch on playback events and every five seconds. After recreation it restores available library items in a paused/idle state, with no automatic network playback. Press Play to prepare and resume. Missing library items are skipped; if the selected item is missing, the next available item is selected at its start. The exact randomized shuffle order is not persisted. State is stored in app-private preferences, with backup disabled. Queue list updates use timeline/track-change events instead of rebuilding on every 300 ms UI poll. Song Info displays reported bitrate/PCM format where available and track-buffer percentage; this is not hardware output or Bit-Perfect verification. Added 13 pure JVM resume checks; pending new CI and device testing.

## Online catalog foundation

Native first-page guest song search uses YouTube Music's internal metadata endpoint, adapted from desktop search/filter structures. It reads client configuration from the official homepage, does not import account cookies, does not resolve audio streams, and stops on errors rather than bypassing restrictions. Query is sent only on explicit search; results open the official service. This undocumented endpoint can change or be unavailable due to region, consent or server policy; live Android verification is pending. Spotify search currently opens the official Spotify app/site; native account integration is not implemented. Added four parser unit tests (fixture-based); CI now runs :app:testDebugUnitTest before building. Playback resumption was built successfully in run 48475124695.

## Spotify account integration (experimental)

Create your own eligible app in the [Spotify Developer Dashboard](https://developer.spotify.com/dashboard), register the exact redirect URI `io.github.akaisin.musickioku.spotify://callback`, and enter the public Client ID in MusicKioku's Spotify workspace. No Client Secret is needed. The browser performs login/consent; the app validates single-use state and exchanges the authorization code using PKCE S256. Refresh/access tokens and pending verifier are encrypted with Android Keystore AES-GCM; no plaintext fallback or tokens in source. Sign out clears local tokens; revoke the app separately in Spotify account settings if desired. Search and read the first page of liked songs (user-library-read); tracks open the official Spotify service. Spotify app eligibility, Premium and access-tier restrictions apply; live login and API behavior still need real-device testing with a registered app. No native streaming, playlist editing or Spotify DRM bypass. Five new unit tests cover PKCE and response fixtures. Previous YouTube catalog CI succeeded (48476010241).

## Equalizer (experimental)

Settings includes the ten desktop EQ band centers (31.25 Hz–16 kHz), ten original presets, custom ±12 dB sliders and persisted settings. The PlaybackService attaches Android AudioEffect Equalizer to its own nonzero ExoPlayer audio session, maps the desktop curve to reported device bands on a log-frequency scale, and releases the effect when disabled, flat, or when the session changes. Positive peak is subtracted for conservative cut-only headroom; device range clipping and filter response may differ. This is not the desktop Rust filter/limiter or bit-perfect playback. Unsupported effects fail without stopping music. Added 13 pure Kotlin EQ checks; CI and physical-device audio tests pending. Spotify integration compiled successfully in run 48477615325; account and API live tests remain pending.

## Stereo PCM DSP (experimental)

Adds a Media3 custom audio processor for decoded 16-bit stereo PCM: preamp -12 to +6 dB (positive UI gain only with limiter enabled), stereo balance and stereo-linked sample-peak limiting at approximately -1 dBFS with immediate attack and 100 ms recovery. Neutral settings copy PCM bytes unchanged within this processor. It does not establish bit-perfect output; float output is disabled for the processing path and other downstream processing may affect peaks. Unsupported formats bypass DSP. This differs from desktop Rust limiter's 2 ms lookahead, and has not been device-tested. Added 13 pure JVM checks. Previous Android Equalizer update passed CI in run 48478804735. AutoMix and overlapping crossfade still require a separate two-stream playback implementation.

## Lookahead limiter and transition foundation

Adds a streaming stereo-linked PCM16 2 ms lookahead limiter with immediate gain reduction, 100 ms recovery and sample-peak ceiling around -1 dBFS. It retains accepted frames until future samples arrive and drains at end of stream or when disabling limiter, without inserting leading silence. Seek/flush intentionally resets queued samples. The active implementation is a Kotlin adaptation, not identical to the desktop Rust filter; it is before downstream audio processing and not a true-peak guarantee. The original GPL-3.0 desktop limiter is also imported into core/src/limiter.rs with its unit tests, but is not yet used by JNI or the playback pipeline. Added Rust equal-power envelope math as a foundation for future dual-stream crossfade, not a playback feature. Added Kotlin streaming tests and hardened preamp to disallow positive gain without limiter. Previous DSP CI 48480338178 passed; new build and device validation pending.

## Local Crossfade (experimental)

Adds opt-in 1–12 second local-file overlap. A second ExoPlayer prepares the next consecutive SAF content URI up to three seconds before the overlap. The primary MediaSession remains authoritative; its audio focus owns the playback. The fade uses equal-power-shaped weights normalized for summed-amplitude headroom and a seek handoff to the primary at the secondary's position. This is not a sample-synchronous single PCM mixer; timing may drift, handoff may gap, and overlapping playback is disabled with EQ/DSP, non-neutral speed/pitch, shuffle or repeat. Pause, focus suppression, queue changes, unexpected seek, errors and volume changes abort the overlap. No online URLs are preloaded. Added standalone JVM math checks; real two-player audio, focus/noisy events and handoff still need physical-device testing. AutoMix BPM, intro/outro analysis and bass crossover remain unimplemented. Previous lookahead CI run 48481345821 passed 8 Rust tests, standalone Kotlin checks and Android build.

## AutoMix phase 1 (experimental)

When enabled alongside local Crossfade, the primary PCM16 stereo processor measures 50 ms RMS windows, retains at most 20 seconds of RMS (no raw samples), and publishes bounded snapshots every ten windows. A positive onset autocorrelation estimates BPM; low-energy/weakly periodic signals produce no estimate. A conservative recent RMS decay heuristic detects likely fade-outs, not future unheard audio. At preparation, the local transition chooses a duration via the desktop Rust automix_transition_ms function over JNI, with a matching Kotlin fallback and fixed-duration fallback if there is insufficient analysis. Seeks, track transitions and audio flushes invalidate snapshots. Analysis runs on-device only, off by default; no extra decoder or network request. This is not full desktop AutoMix: no beat phase alignment, incoming intro skip, bass crossover or sample-synchronous mix. PCM windows can lead audible playback by buffering; actual playback/accuracy requires physical-device tests. Previous crossfade CI run 48482181127 succeeded. Added standalone Kotlin analysis tests; new CI pending.

## AutoMix phase 2: local intro probe

Opt-in Skip quiet intro works with AutoMix + Crossfade. MediaExtractor/MediaCodec probe a supported authorized content URI before shadow preparation, off the UI thread. The detector uses 50 ms PCM windows, -46 dBFS RMS with a -34 dBFS peak guard, three sustained audible windows, and a 100 ms safety lead-in. At most 2.5 seconds can be skipped. Uncertain results, isolated transients, unknown formats, encrypted samples, nonzero initial decoder timestamps and timeouts fall back to no skip. The probe is limited to the first 3 seconds of analyzed PCM; the 3.5 second decode-loop deadline does not bound a blocking content-provider open or codec operation. One cancellable worker only, cancelled on timeline/seek/pause or when shadow playback prepares. A content provider may itself be cloud-backed. The secondary starts at the accepted offset, and its remaining duration is checked. Shadow output is muted before restoring primary gain during cancellation. Beat phase alignment, bass crossover, gapless handoff and device tests remain outstanding. Added eleven standalone intro-detector checks. Previous AutoMix Phase 1 CI 48482974908 passed.

## AutoMix phase 3: bass swap (experimental)

Opt-in 140 Hz bass swap adapts the desktop audio.rs one-pole low-band split and ramps: incoming bass enters after 35% progress, outgoing bass ducks by roughly 69%. Relative attenuation compensates for the existing broadband player volume and preserves conservative headroom. Independent per-player PCM16 stereo processors smooth gains over 15 ms, preserve neutral samples within the stage, and reset to neutral on abort/handoff. If both processors are not configured for supported PCM when overlap starts, the ordinary crossfade is used. Controls are applied to decoded buffers, not sample-synchronized audible output; independent Android sinks may introduce timing offsets, so this is not equivalent to the desktop mixer. Beat alignment remains outstanding. Probe cancellation must finish before allocating a shadow decoder, and the player is captured before releasing the session. Tests cover curve boundaries, headroom, neutral pass-through, stereo isolation and 40 Hz/1 kHz response. Previous Intro Detection CI 48483783665 passed; new CI and physical-device tests pending.

## AutoMix phase 4: approximate beat alignment

Opt-in Beat alignment uses sequential local decoder probes of the outgoing tail (starting 19 seconds before end) and incoming head, plus the optional existing intro probe. Each beat probe inspects up to 10 seconds of 25 ms PCM RMS windows and validates decoder timestamps; no raw samples are stored. The analysis estimates a beat period and circular onset phase. Weak grids, incompatible tempos (>2.5% period difference), large shifts (>200 ms), unsupported formats and failures fall back to the existing transition. No audible material is skipped by the beat alignment itself; no tempo stretching. A bounded single seek correction at handoff may reduce 120–700 ms position drift if the primary becomes ready within 650 ms. This is an approximate cue, not guaranteed beat sync or gapless handoff. Individual decode loops have 4.5-second deadlines but blocking providers/codec calls may exceed them. Only one worker, cancelled on seek/pause/queue changes; analysis may fall back or miss the overlap if late. Added 16 standalone grid/collector tests, including drift-free 44.1 kHz window boundaries; new CI and physical-device tests pending. Previous bass-swap CI 48484863331 succeeded; earlier superseded run cancelled.

## Audio output phase 1: route and capability diagnostics

Settings and Song Info now distinguish selected media format, last configured primary Media3 sink input, anticipated media route (API 33+), system default output rate/buffer and connected output-device capabilities. Android 14+ USB devices are queried for supported mixer profiles, including advertised BIT_PERFECT behavior; matching rate/channel count/encoding is reported as capability only, not active routing or exact channel layout. Device callbacks and the existing service checkpoint refresh the snapshot. The app does not set preferred mixer attributes, force a route or enable float output; physical AudioTrack/DAC rate, actual latency, Bluetooth codec, hardware bit depth and bit-perfect playback remain unverified. No added dangerous permissions. Added 13 standalone Kotlin tests. Previous Beat Alignment CI 48485956792 passed. New CI/device tests pending.

## Audio output phase 2: Hi-Res preferred mode

Opt-in Hi-Res mode builds a separate Media3 sink with float output enabled and no custom PCM16 processors. Session EQ and local crossfade are bypassed, speed/pitch constrained to 1x, and effect settings retained. Requested mode is persisted; the service applies it only when playWhenReady is false, replacing the session player on the same looper with queue, current item, position, volume, repeat and shuffle flag copied. It does not auto-prepare or autoplay, and exact shuffled permutation is not preserved. UI shows requested versus active mode; Play resumes using the new player. Media3 may use float32 for supported high-resolution PCM; actual hardware format, resampling, USB mixer preference and bit-perfect output remain unverified. No forced volume increase. Added 12 JVM policy checks; player replacement and output quality need device tests. Previous output diagnostics CI 48486931607 succeeded. New build pending.

## Audio output phase 3: USB mixer preference (experimental)

Android 14+ Hi-Res mode offers session-only selection of an already routed USB DAC. On the next primary sink configuration, the app predicts ordinary stereo PCM16 or float32 from Media3's input format, checks that the selected USB device is the sole anticipated media route, and requests an exact supported DEFAULT mixer profile (sample rate, encoding, stereo channel mask). It does not force routing, request BIT_PERFECT, bypass hardware volume, or overwrite existing preferences. Readback reports an accepted preference, not the actual AudioTrack/DAC format. The service checks for route/selection changes every five seconds and clears only preferences it owns, including on sink reset, mode exit and release; a failed cleanup is reported. USB device IDs are not persisted. A compatible existing stream may need to be reselected/reconfigured; same-format transitions may reuse the sink. Actual negotiation, output latency and DAC verification need hardware tests. Added 17 standalone policy checks; previous Hi-Res CI 48487991010 succeeded. New CI pending.

## Audio output phase 4: AudioTrack telemetry and media buffer profiles

Primary-player Media3 1.5.1 analytics report AudioTrack initialization/release parameters, PCM encoding, sample rate, channel-mask bit count, offload/tunneling flags, configured buffer capacity and underrun events. The report is not an actual DAC negotiation, route measurement or latency measurement. Counters reset when the primary player is replaced. Responsive, Balanced and Deep load-control profiles set 12–30, 50–50, and 60–120 second targets with 16/32/64 MiB target allocations respectively; these are Media3 targets, not hard memory caps. Changes persist and apply only with playback paused through the existing session replacement path; playback remains paused, queue and position retained. A manual Deep recommendation appears after three underrun events, but underruns can have causes unrelated to buffering. No automatic bit-perfect request: Android BIT_PERFECT may bypass system volume, requiring explicit hardware-volume safety and hardware verification. Prior USB mixer CI 48488984692 passed. New tests and Android compilation pending.

## Next-track preload phase 1

Opt-in RAM-only whole-file preload for Android local media/external-storage document providers. During stable playback, within 45 seconds of the end and with at least eight seconds of current media buffered (or the remaining duration if shorter), one worker reads the next known-size file into an immutable byte snapshot. Responsive/Balanced/Deep per-file targets are 8/16/32 MiB, with 8 MiB on low-RAM devices; the shared snapshot/reservation budget is 32 MiB, not the total app RAM limit. Unknown/oversized/truncated/changed-length files, remote providers, and failed reads fall back to ordinary Media3 playback. Both primary and shadow progressive sources can consume a complete snapshot via ByteArrayDataSource; no promise if Media3 already opened the source. Leases preserve existing readers while invalidation removes future hits. Queue changes, seeks, pause, errors, disable and teardown cancel/invalidate future preloads; cooperative checks cannot interrupt a blocking provider read immediately. No persistent disk cache, credentials, online fetching or partial-file mixing. A same-size source edit after snapshot creation is not detected, so disable preload for externally edited files. Tests cover eligibility, exact length and shared snapshot budget. Previous buffer CI 48490102506 passed; new CI and device tests pending.

## Desktop-first rewrite — phase 1

Imported five original desktop DSP files without changes (verified by Git blob SHA in CI), and extracted the original pitch and AutoMix functions. The Android PCM16 stereo processor calls Rust through JNI, in the original Bridge order EQ → reverb → stereo → limiter; app-specific preamp and Android session EQ are removed. Retain the desktop no-clip toggle, crossfeed presets, mono, balance, reverb room and amount, limiter. Android adaptation suppresses the limiter's initial delay and drains remaining frames at EOS. Native failure bypasses effects rather than substituting a different algorithm. Spectrum is imported but not active. This is not full desktop parity: PCM16 conversion, stream resets, existing interim dual-player crossfade, decoding, provider integrations and UI still need migration. New CI/device tests pending.

## Desktop-first rewrite — phase 2

The new independent main root CI 48494311188 succeeded. Original desktop tempo.rs, mix.rs, model.rs and locale.rs are imported byte-for-byte and checked in CI, alongside the five previous DSP modules. Use the desktop rodio Source API without playback backend, serde and egui model geometry dependency. The full desktop Tempo and recommendation diversity algorithms compile and run upstream unit tests but are not yet the live Android playback/queue engine. JNI now calls the original BPM estimator with positive amplitude flux from bounded 30-second RMS windows and the original duration policy; no substitute Kotlin BPM/transition policy. The prior recent-fade heuristic and Android-only +/-200 ms beat-phase feature are retired; natural outro is unknown until the real end-of-file decode scan is ported. Existing intro/bass/two-player implementation remains temporary. No PC files or legacy-main changes. New CI and hardware tests pending.

## Repository boundary

MusicKioku PC is the original, read-only reference repository. MusicKioku Android is developed independently on main, always based on PC; no changes of any kind may be made to the PC repository by Android development. Phase 2 CI failed because serde 1.0.229 was yanked; only the Android dependency is pinned to 1.0.228 pending validation.
