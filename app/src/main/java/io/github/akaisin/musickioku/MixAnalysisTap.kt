package io.github.akaisin.musickioku

import android.content.Context
import android.content.SharedPreferences
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** Samples are inspected only when AutoMix is enabled. Analysis stays on-device.
 * Audio thread writes bounded windows; main thread consumes immutable snapshots. */
class MixAnalysisTap(context: Context) {
    private val prefs=context.applicationContext.getSharedPreferences("crossfade",Context.MODE_PRIVATE)
    @Volatile private var enabled=prefs.getBoolean("enabled",false) && prefs.getBoolean("automix",false)
    private val generation=AtomicLong()
    private data class Snapshot(val generation:Long,val values:FloatArray)
    private val latest=AtomicReference<Snapshot?>(null)
    private var localGeneration=-1L
    private var rate=48000
    private var accumulator=MixWindowAccumulator(rate)
    private val listener=SharedPreferences.OnSharedPreferenceChangeListener{_,_->
        val next=prefs.getBoolean("enabled",false)&&prefs.getBoolean("automix",false)
        if(next!=enabled){enabled=next;invalidate()}
    }
    init{prefs.registerOnSharedPreferenceChangeListener(listener)}
    fun invalidate(){generation.incrementAndGet();latest.set(null)}
    fun flush(sampleRate:Int){
        rate=sampleRate.coerceAtLeast(1)
        invalidate()
        localGeneration=generation.get()
        accumulator=MixWindowAccumulator(rate)
    }
    fun observe(input:ByteBuffer){
        if(!enabled || input.remaining()%4!=0)return
        val current=generation.get()
        if(current!=localGeneration){localGeneration=current;accumulator=MixWindowAccumulator(rate)}
        // Independent absolute reads; do not change the caller's position or byte order.
        val b=input.duplicate().order(ByteOrder.nativeOrder())
        while(b.remaining()>=4){
            if(accumulator.push(b.short.toInt(),b.short.toInt()) && accumulator.completed%10L==0L){
                latest.set(Snapshot(current,accumulator.snapshot()))
            }
        }
    }
    fun analysis():MixAnalysis?{
        if(!enabled)return null
        val s=latest.get()?:return null
        if(s.generation!=generation.get() || s.values.size<80)return null
        val result=AutoMixAnalysis.analyze(s.values,NativeCore::estimateBpm)
        return result.takeIf{s.generation==generation.get()}
    }
    fun close(){prefs.unregisterOnSharedPreferenceChangeListener(listener);enabled=false;invalidate()}
}
