package io.github.akaisin.musickioku

import kotlin.math.abs

fun main() {
    val dsp=StereoDsp(48000)
    dsp.process(-32768,32767)
    check(dsp.left==-32768 && dsp.right==32767)
    dsp.configure(DspConfig(balance=1f))
    dsp.process(10000,10000);check(dsp.left==0 && dsp.right==10000)
    dsp.configure(DspConfig(balance=-1f))
    dsp.process(10000,10000);check(dsp.left==10000 && dsp.right==0)
    dsp.configure(DspConfig(preampDb=-6f))
    dsp.process(20000,-20000);check(abs(dsp.left-10024)<=1 && dsp.left==-dsp.right)
    dsp.configure(DspConfig(limiter=true,preampDb=6f))
    dsp.process(32767,-16384);check(abs(dsp.left)<=29203 && abs(dsp.right)<=29203)
    check(abs(dsp.right*2+dsp.left)<=2)
    dsp.configure(DspConfig(limiter=true))
    dsp.reset()
    dsp.process(1000,-1000);check(dsp.left==1000 && dsp.right==-1000)
    dsp.process(-32768,1000);check(dsp.left>=-29203)
    dsp.process(1000,1000);check(dsp.left in 1..999)
    repeat(48000){dsp.process(1000,1000)}
    check(dsp.left==1000)
    dsp.configure(DspConfig())
    dsp.process(32767,-32768);check(dsp.left==32767 && dsp.right==-32768)
    check(DspConfig(true,Float.NaN,Float.POSITIVE_INFINITY).safe()==DspConfig(true))
    check(DspConfig(true,99f,-99f).safe()==DspConfig(true,6f,-1f))
    println("Stereo DSP: 13 checks passed")
}
