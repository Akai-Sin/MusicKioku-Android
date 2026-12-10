package io.github.akaisin.musickioku
fun main(){
    check(OutputMode.parse(null)==OutputMode.DSP)
    check(OutputMode.parse("invalid")==OutputMode.DSP)
    check(OutputMode.parse("HI_RES")==OutputMode.HI_RES)
    check(OutputMode.DSP.usesEffects && !OutputMode.DSP.floatPreferred)
    check(!OutputMode.HI_RES.usesEffects && OutputMode.HI_RES.floatPreferred)
    check(OutputMode.HI_RES.playback(2f,.5f)==(1f to 1f))
    check(OutputMode.DSP.playback(1.25f,.75f)==(1.25f to .75f))
    check(OutputMode.DSP.playback(Float.NaN,Float.POSITIVE_INFINITY)==(1f to 1f))
    check(OutputMode.DSP.playback(9f,0f)==(2f to .5f))
    check(!OutputModePolicy.canSwitch(OutputMode.DSP,OutputMode.HI_RES,true))
    check(OutputModePolicy.canSwitch(OutputMode.DSP,OutputMode.HI_RES,false))
    check(!OutputModePolicy.canSwitch(OutputMode.HI_RES,OutputMode.HI_RES,false))
    println("Output mode policy: 12 checks passed")
}
