package io.github.akaisin.musickioku

/** Android-only backend routing. Never hand off while Media3 is playing.
 * Before the first playback of a selection, a zero-position buffering
 * state is also eligible. Do not confuse rebuffering with startup. */
internal object NativePlaybackLifecycle {
    fun canProbe(playWhenReady:Boolean,isPlaying:Boolean,position:Long,duration:Long,
        initialBuffering:Boolean=false,suppressed:Boolean=false,hasPlayed:Boolean=false):Boolean {
        if(position<0||isPlaying)return false
        if(!playWhenReady)return true
        return initialBuffering&&!suppressed&&!hasPlayed&&position==0L&&
            (duration<0L||duration>0L)
    }
    // Only the online range path owns its own bounded speculative cache.
    // Local and raw routes retain the existing Media3-preload exclusion.
    fun configEligible(balanced:Boolean,matching:Boolean,preloadEnabled:Boolean,rangeMode:Boolean):Boolean =
        balanced&&matching&&(!preloadEnabled||rangeMode)
    // The minimal head is for gapless preparation even with full-track
    // preload disabled. Avoid optional full-track caching on low-RAM devices.
    fun fullRangePreload(enabled:Boolean,lowRam:Boolean):Boolean=enabled&&!lowRam
    fun keepCpu(native:Boolean,playWhenReady:Boolean,readyOrBuffering:Boolean,frozen:Boolean,destroying:Boolean):Boolean =
        native&&playWhenReady&&readyOrBuffering&&!frozen&&!destroying
}

/** Main-looper, conservative latch. A brief isPlaying=true followed by
 * buffering must not reopen the startup handoff window for this selection. */
internal class NativeStartupWindow<K:Any>{
    private var selection:K?=null
    private var played=false
    fun observe(key:K,isPlaying:Boolean):Boolean{
        if(selection!=key){selection=key;played=false}
        if(isPlaying)played=true
        return played
    }
}
