package io.github.akaisin.musickioku

import kotlin.math.abs
import kotlin.math.sqrt

/** Conservative leading-silence detector. A brief audible event before a
 * sustained onset prevents skipping. No raw PCM is retained. */
class IntroSilenceDetector(sampleRate: Int, private val channels: Int) {
    init { require(sampleRate in 8000..192000 && channels in 1..2) }
    private val windowFrames = sampleRate / 20
    private var frames = 0
    private var sum = 0.0
    private var peak = 0.0
    private var windows = 0
    private var firstAudible = -1
    private var consecutive = 0
    var finished = false
        private set
    var skipMs = 0L
        private set

    companion object {
        const val RMS_THRESHOLD = 0.005011872336 // -46 dBFS
        const val PEAK_THRESHOLD = 0.01995262315 // -34 dBFS transient guard
        const val MAX_WINDOWS = 60 // 3 seconds
        const val MAX_SKIP_MS = 2500L
    }

    fun push(left: Int, right: Int = left) {
        if(finished)return
        val a = left.coerceIn(-32768,32767)/32768.0
        val b = right.coerceIn(-32768,32767)/32768.0
        sum += if(channels==1)a*a else (a*a+b*b)*0.5
        peak = maxOf(peak,abs(a),if(channels==2)abs(b) else 0.0)
        frames++
        if(frames<windowFrames)return
        val audible = sqrt(sum/frames)>=RMS_THRESHOLD || peak>=PEAK_THRESHOLD
        if(audible){
            if(firstAudible<0)firstAudible=windows
            consecutive++
            if(consecutive>=3){
                val onsetMs=firstAudible*50L
                // Never skip beyond the detected quiet interval. Leave 100 ms lead-in.
                skipMs=if(onsetMs>=300L && onsetMs<=2600L)
                    (onsetMs-100L).coerceIn(0L,MAX_SKIP_MS) else 0L
                finished=true
            }
        } else if(firstAudible>=0) {
            // Preserve isolated transients or quiet musical phrases.
            finished=true
            skipMs=0L
        }
        windows++
        if(windows>=MAX_WINDOWS)finished=true
        frames=0;sum=0.0;peak=0.0
    }
}
