package io.github.akaisin.musickioku
import kotlin.math.*

fun main(){
    check(BassSwapMath.relativeGains(0f)==FadeWeights(1f,0f))
    val end=BassSwapMath.relativeGains(1f)
    check(end.outgoing==0f && abs(end.incoming-1f)<1e-6f)
    check(BassSwapMath.relativeGains(.2f).incoming==0f)
    check(BassSwapMath.relativeGains(.8f).outgoing<1e-5f)
    check(BassSwapMath.relativeGains(.8f).incoming>.8f)
    check(BassSwapMath.relativeGains(Float.NaN)==FadeWeights(1f,0f))
    repeat(1001){i->
        val p=i/1000f
        val w=CrossfadeMath.weights(p)
        val b=BassSwapMath.relativeGains(p)
        check(b.outgoing in 0f..1f && b.incoming in 0f..1f)
        check(w.outgoing*b.outgoing+w.incoming*b.incoming<=1.000001f)
    }
    val flat=BassBandFilter(48000)
    repeat(4800){i->val x=(20000*sin(i*.07)).roundToInt();flat.process(x,-x);check(flat.left==x && flat.right==-x)}
    fun ratio(hz:Double):Double{
        val f=BassBandFilter(48000,0f)
        var input=0.0;var output=0.0
        repeat(48000){i->
            val v=(10000*sin(i*2*PI*hz/48000)).roundToInt()
            f.process(v,-v)
            if(i>=24000){input+=v.toDouble()*v;output+=f.left.toDouble()*f.left;check(abs(f.left+f.right)<=1)}
        }
        return sqrt(output/input)
    }
    check(ratio(40.0)<.35)
    check(ratio(1000.0)>.95)
    val f=BassBandFilter(48000,0f)
    repeat(4800){f.process(12000,0)}
    check(abs(f.left)<=1 && f.right==0)
    f.setTarget(1f);f.process(12000,0)
    check(f.left in 1..100)
    repeat(48000){f.process(12000,0)}
    check(f.left==12000 && f.right==0)
    println("Bass swap: envelope, headroom, neutral, frequency response and stereo isolation checks passed")
}
