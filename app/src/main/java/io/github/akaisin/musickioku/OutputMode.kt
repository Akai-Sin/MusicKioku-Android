package io.github.akaisin.musickioku

enum class OutputMode { DSP, HI_RES;
    companion object {
        fun parse(value:String?):OutputMode=entries.firstOrNull{it.name==value}?:DSP
    }
    val usesEffects:Boolean get()=this==DSP
    val floatPreferred:Boolean get()=this==HI_RES
    fun playback(speed:Float,pitch:Float):Pair<Float,Float> =
        if(this==HI_RES) 1f to 1f else
            (speed.takeIf{it.isFinite()}?.coerceIn(.5f,2f)?:1f) to
            (pitch.takeIf{it.isFinite()}?.coerceIn(.5f,2f)?:1f)
}
data class OutputModeState(val requested:OutputMode=OutputMode.DSP,
    val active:OutputMode?=null,val message:String="Waiting for playback service.",
    val requestedBuffer:BufferProfile=BufferProfile.BALANCED,val activeBuffer:BufferProfile?=null)
object OutputModePolicy {
    fun canSwitch(active:OutputMode,requested:OutputMode,playWhenReady:Boolean):Boolean =
        active!=requested && !playWhenReady
}
