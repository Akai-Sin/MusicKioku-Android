#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
src=app/src/main/java/io/github/akaisin/musickioku
kotlinc "$src/Lyrics.kt" scripts/LyricsTest.kt -include-runtime -d "$work/lyrics.jar"
java -jar "$work/lyrics.jar"
kotlinc "$src/ThemeCatalog.kt" "$src/LocalMix.kt" scripts/PortTest.kt -include-runtime -d "$work/port.jar"
java -jar "$work/port.jar"

kotlinc "$src/Playlists.kt" scripts/PlaylistTest.kt -include-runtime -d "$work/playlists.jar"
java -jar "$work/playlists.jar"

kotlinc "$src/ResumeQueue.kt" scripts/ResumeTest.kt -include-runtime -d "$work/resume.jar"
java -jar "$work/resume.jar"

kotlinc "$src/EqualizerCurves.kt" scripts/EqTest.kt -include-runtime -d "$work/eq.jar"
java -jar "$work/eq.jar"

kotlinc "$src/CrossfadeMath.kt" scripts/CrossfadeTest.kt -include-runtime -d "$work/crossfade.jar"
java -jar "$work/crossfade.jar"

kotlinc "$src/CrossfadeMath.kt" "$src/BassSwapMath.kt" scripts/BassSwapTest.kt -include-runtime -d "$work/bass.jar"
java -jar "$work/bass.jar"

kotlinc "$src/AudioOutputMath.kt" scripts/AudioOutputTest.kt -include-runtime -d "$work/output.jar"
java -jar "$work/output.jar"

kotlinc "$src/OutputMode.kt" "$src/AudioOutputMath.kt" "$src/BufferProfile.kt" scripts/OutputModeTest.kt -include-runtime -d "$work/mode.jar"
java -jar "$work/mode.jar"

kotlinc "$src/AudioOutputMath.kt" "$src/UsbMixerPolicy.kt" scripts/UsbMixerTest.kt -include-runtime -d "$work/usb.jar"
java -jar "$work/usb.jar"

kotlinc "$src/AudioOutputMath.kt" "$src/OutputMode.kt" "$src/BufferProfile.kt" scripts/BufferProfileTest.kt -include-runtime -d "$work/buffer.jar"
java -jar "$work/buffer.jar"

kotlinc "$src/AudioOutputMath.kt" "$src/OutputMode.kt" "$src/BufferProfile.kt" "$src/PreloadMemory.kt" scripts/PreloadTest.kt -include-runtime -d "$work/preload.jar"
java -jar "$work/preload.jar"

kotlinc "$src/PcmOutputPump.kt" scripts/PcmOutputTest.kt -include-runtime -d "$work/pcm-output.jar"
java -jar "$work/pcm-output.jar"

kotlinc "$src/PlaybackCommands.kt" scripts/PlaybackCommandsTest.kt -include-runtime -d "$work/playback-commands.jar"
java -jar "$work/playback-commands.jar"

kotlinc "$src/SessionQueue.kt" scripts/SessionQueueTest.kt -include-runtime -d "$work/session-queue.jar"
java -jar "$work/session-queue.jar"

kotlinc "$src/RenderedClock.kt" scripts/RenderedClockTest.kt -include-runtime -d "$work/rendered-clock.jar"
java -jar "$work/rendered-clock.jar"

kotlinc "$src/RenderedClock.kt" "$src/HandoffClock.kt" scripts/HandoffClockTest.kt -include-runtime -d "$work/handoff-clock.jar"
java -jar "$work/handoff-clock.jar"

kotlinc "$src/CuePlanner.kt" scripts/CuePlannerTest.kt -include-runtime -d "$work/cue-planner.jar"
java -jar "$work/cue-planner.jar"

kotlinc "$src/ManualHandoff.kt" scripts/ManualHandoffTest.kt -include-runtime -d "$work/manual-handoff.jar"
java -jar "$work/manual-handoff.jar"

kotlinc "$src/SourceCompatibility.kt" scripts/SourceCompatibilityTest.kt -include-runtime -d "$work/source-compatibility.jar"
java -jar "$work/source-compatibility.jar"

kotlinc "$src/BackendProbeGate.kt" scripts/BackendProbeGateTest.kt -include-runtime -d "$work/backend-probe-gate.jar"
java -jar "$work/backend-probe-gate.jar"

kotlinc "$src/OutputRecovery.kt" scripts/OutputRecoveryTest.kt -include-runtime -d "$work/output-recovery.jar"
java -jar "$work/output-recovery.jar"

kotlinc "$src/NativePlaybackLifecycle.kt" scripts/NativePlaybackLifecycleTest.kt -include-runtime -d "$work/native-lifecycle.jar"
java -jar "$work/native-lifecycle.jar"

kotlinc "$src/AudioOutputMath.kt" "$src/RawPcmPolicy.kt" scripts/RawPcmPolicyTest.kt -include-runtime -d "$work/raw-pcm-policy.jar"
java -jar "$work/raw-pcm-policy.jar"

kotlinc "$src/RawOutputGuard.kt" scripts/RawOutputGuardTest.kt -include-runtime -d "$work/raw-output-guard.jar"
java -jar "$work/raw-output-guard.jar"

kotlinc "$src/RawServicePolicy.kt" scripts/RawServicePolicyTest.kt -include-runtime -d "$work/raw-service-policy.jar"
java -jar "$work/raw-service-policy.jar"

kotlinc "$src/PcmOutputPump.kt" "$src/PlaybackCommands.kt" scripts/RawLifecycleTest.kt -include-runtime -d "$work/raw-lifecycle.jar"
java -jar "$work/raw-lifecycle.jar"

kotlinc "$src/HttpRangePolicy.kt" scripts/HttpRangePolicyTest.kt -include-runtime -d "$work/http-range.jar"
java -jar "$work/http-range.jar"

kotlinc "$src/LosslessExport.kt" scripts/LosslessExportTest.kt -include-runtime -d "$work/lossless-export.jar"
java -jar "$work/lossless-export.jar"

kotlinc "$src/NativeCore.kt" "$src/NativeRangeTransport.kt" "$src/HttpRangePolicy.kt" "$src/HttpRangeSession.kt" scripts/RangeCancellationTest.kt -include-runtime -d "$work/range-cancellation.jar"
java -jar "$work/range-cancellation.jar"

# Metadata-only provider mix pool policy; no network/account required.
kotlinc "$src/ProviderMixPools.kt" scripts/ProviderMixTest.kt -include-runtime -d "$work/provider-mix.jar"
java -jar "$work/provider-mix.jar"
