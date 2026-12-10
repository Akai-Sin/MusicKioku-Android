package io.github.akaisin.musickioku

/** Android-only service policy. Prefer a paused switch; allow a bounded startup
 * handoff after an explicit Play, away from EOF and legacy crossfade windows. */
internal object NativePlaybackLifecycle {
    const val STARTUP_WINDOW_MS=5000L
    const val MIN_LIVE_DURATION_MS=30000L
    fun canProbe(playWhenReady:Boolean,isPlaying:Boolean,position:Long,duration:Long):Boolean {
        if(position<0)return false
        if(!playWhenReady)return !isPlaying
        return isPlaying&&position<=STARTUP_WINDOW_MS&&duration>=MIN_LIVE_DURATION_MS&&position<duration
    }
    // Playing position advances during an asynchronous probe; identity and
    // discontinuity revision are checked separately by the service.
    fun positionKey(playing:Boolean,position:Long):Long=if(playing)0L else position
    fun keepCpu(native:Boolean,playWhenReady:Boolean,readyOrBuffering:Boolean,frozen:Boolean,destroying:Boolean):Boolean =
        native&&playWhenReady&&readyOrBuffering&&!frozen&&!destroying
}
