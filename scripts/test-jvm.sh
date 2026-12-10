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

kotlinc "$src/StereoDsp.kt" scripts/DspTest.kt -include-runtime -d "$work/dsp.jar"
java -jar "$work/dsp.jar"

kotlinc "$src/StereoDsp.kt" "$src/LookaheadDsp.kt" scripts/LookaheadTest.kt -include-runtime -d "$work/lookahead.jar"
java -jar "$work/lookahead.jar"

kotlinc "$src/CrossfadeMath.kt" scripts/CrossfadeTest.kt -include-runtime -d "$work/crossfade.jar"
java -jar "$work/crossfade.jar"

kotlinc "$src/AutoMixAnalysis.kt" scripts/AutoMixTest.kt -include-runtime -d "$work/automix.jar"
java -jar "$work/automix.jar"

kotlinc "$src/IntroSilenceDetector.kt" scripts/IntroTest.kt -include-runtime -d "$work/intro.jar"
java -jar "$work/intro.jar"

kotlinc "$src/CrossfadeMath.kt" "$src/BassSwapMath.kt" scripts/BassSwapTest.kt -include-runtime -d "$work/bass.jar"
java -jar "$work/bass.jar"

kotlinc "$src/BeatGridMath.kt" scripts/BeatGridTest.kt -include-runtime -d "$work/beat.jar"
java -jar "$work/beat.jar"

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
