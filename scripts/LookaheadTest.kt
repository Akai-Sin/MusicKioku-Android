package io.github.akaisin.musickioku

import kotlin.math.abs
fun main() {
    val dsp=LookaheadDsp(48000)
    check(dsp.delayFrames==96)
    check(LookaheadDsp(44100).delayFrames==88)
    repeat(96){check(!dsp.push(it,-it))}
    check(dsp.pendingFrames==96)
    check(dsp.push(96,-96) && dsp.left==0 && dsp.right==0)
    for(i in 97..200) { check(dsp.push(i,-i)); check(dsp.left==i-96 && dsp.right==-(i-96)) }
    for(i in 105..200){check(dsp.pop() && dsp.left==i && dsp.right==-i)}
    check(!dsp.pop() && dsp.pendingFrames==0)
    dsp.reset()
    dsp.configure(DspConfig(limiter=true,preampDb=6f))
    var count=0
    var max=0
    repeat(5000){i->
        val sample=if(i%127==0)32767 else -1000
        if(dsp.push(sample,-sample)){count++;max=maxOf(max,abs(dsp.left));check(dsp.left==-dsp.right)}
    }
    while(dsp.pop()){count++;max=maxOf(max,abs(dsp.left))}
    check(count==5000 && max<=29203 && max>=29000)
    dsp.reset()
    dsp.configure(DspConfig(limiter=true))
    repeat(20){check(!dsp.push(1000,-1000))}
    repeat(20){check(dsp.pop() && dsp.left==1000 && dsp.right==-1000)}
    check(!dsp.pop())
    dsp.reset()
    dsp.configure(DspConfig(limiter=true,balance=1f))
    repeat(97){dsp.push(1000,1000)}
    check(dsp.left==0 && dsp.right==1000)
    dsp.reset()
    dsp.configure(DspConfig(limiter=true))
    repeat(96){dsp.push(10000,10000)}
    check(dsp.push(32767,32767) && dsp.left<10000)
    while(dsp.pop()){}
    repeat(48000){dsp.push(1000,1000)}
    check(dsp.left==1000)
    dsp.reset()
    check(dsp.pendingFrames==0 && !dsp.pop())
    println("Lookahead DSP: streaming delay, ordering, stereo link, ceiling, tail drain and recovery checks passed")
}
