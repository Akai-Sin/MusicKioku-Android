package io.github.akaisin.musickioku

/** Scheduling adapter for desktop audio.rs: music_end, ending detection and Fading::start.
 * Original tail/BPM/lead analysis remains in Rust. Millisecond rounding is Android-specific. */
internal data class CueAnalysis(val silenceMs:Long,val naturalFadeMs:Long,val fadeMs:Int,
    val leadMs:Long,val auto:Boolean)
internal data class CueSchedule(val triggerMs:Long,val fadeMs:Int,val leadMs:Long,val auto:Boolean,val hold:Boolean)
internal object CuePlanner {
    fun schedule(duration:Long,position:Long,speed:Float,cue:CueAnalysis):CueSchedule?{
        if(duration<=0||position<0||position>=duration||!speed.isFinite()||speed !in .5f..2f||
            cue.fadeMs !in 1000..12000||cue.silenceMs !in 0..31000L||
            cue.naturalFadeMs !in 0..31000L||cue.leadMs !in 0..8000L)return null
        val span=(cue.fadeMs*speed.toDouble()).toLong()
        val musicEnd=(duration-cue.silenceMs).coerceAtLeast(0L)
        val end=if(musicEnd>2*span)musicEnd else duration
        if(end<=2*span||position>=end)return null
        val trigger=end-span
        val remaining=end-maxOf(trigger,position)
        val realLeft=(remaining/speed.toDouble()).toLong()
        // If analysis arrives too late, keep the already prepared EOF source.
        if(realLeft<40)return null
        val fade=minOf(cue.fadeMs.toLong(),realLeft).toInt()
        val hold=cue.naturalFadeMs*2>=remaining&&realLeft<=cue.fadeMs
        return CueSchedule(trigger,fade,cue.leadMs,cue.auto,hold)
    }
}
