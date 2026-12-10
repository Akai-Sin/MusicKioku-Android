package io.github.akaisin.musickioku

import android.content.Context
import android.content.SharedPreferences
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

object DspStatus {
    private val mutable=MutableStateFlow("Waiting for decoded PCM.")
    val state=mutable.asStateFlow()
    internal fun publish(value:String){mutable.value=value}
}
data class DesktopDspSettings(val limiter:Boolean=false,val crossfeed:Int=0,val mono:Boolean=false,
    val balance:Int=0,val reverb:Int=0,val room:Int=0){
    val bypass get()=!limiter&&crossfeed==0&&!mono&&balance==0&&reverb==0
}
class DspSettings(context:Context){
    internal val prefs=context.applicationContext.getSharedPreferences("pcm_dsp",Context.MODE_PRIVATE)
    fun load():DesktopDspSettings{
        // Preserve prior balance value; the Android-only preamp is intentionally retired.
        val balance=if(prefs.contains("balance_pc"))prefs.getInt("balance_pc",0)
            else (prefs.getFloat("balance",0f).takeIf{it.isFinite()}?.coerceIn(-1f,1f)?.times(100)?:0f).roundToInt()
        return DesktopDspSettings(prefs.getBoolean("limiter",false),prefs.getInt("crossfeed",0).coerceIn(0,3),
            prefs.getBoolean("mono",false),balance.coerceIn(-100,100),prefs.getInt("reverb",0).coerceIn(0,100),
            prefs.getInt("room",0).coerceIn(0,2))
    }
    fun save(v:DesktopDspSettings){
        prefs.edit().putBoolean("limiter",v.limiter).putInt("crossfeed",v.crossfeed.coerceIn(0,3))
            .putBoolean("mono",v.mono).putInt("balance_pc",v.balance.coerceIn(-100,100))
            .putInt("reverb",v.reverb.coerceIn(0,100)).putInt("room",v.room.coerceIn(0,2)).apply()
    }
}
private data class Snapshot(val eq:EqConfig,val dsp:DesktopDspSettings)

/** PCM16 adapter. Desktop EQ -> reverb -> stereo -> limiter. No Android AudioEffect EQ.
 * Suppress leading lookahead zeros and drain pending samples at EOS to retain frame count. */
@UnstableApi
class MusicDspProcessor(context:Context):BaseAudioProcessor(){
    private val store=DspSettings(context)
    private val eq=EqSettings(context)
    private val config=AtomicReference(Snapshot(eq.load(),store.load()))
    private val listener=SharedPreferences.OnSharedPreferenceChangeListener{_,_->config.set(Snapshot(eq.load(),store.load()))}
    private var id=0L
    private var applied:Snapshot?=null
    private var delay=0
    private var discard=0
    private var pending=0
    private val samples=ShortArray(4096)
    private val spectrumBuffer=FloatArray(24)
    private var spectrumRequest:SpectrumStatus.Request?=null
    private var spectrumReady=false
    private var lastSpectrumMs=0L
    init{store.prefs.registerOnSharedPreferenceChangeListener(listener);eq.prefs.registerOnSharedPreferenceChangeListener(listener)}
    override fun onConfigure(inputAudioFormat:AudioProcessor.AudioFormat):AudioProcessor.AudioFormat =
        if(inputAudioFormat.encoding==C.ENCODING_PCM_16BIT&&inputAudioFormat.channelCount==2&&
            inputAudioFormat.sampleRate in 8000..192000)inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET
    private fun destroy(){
        if(id!=0L)runCatching{NativeDesktopDsp.destroy(id)}
        id=0L;applied=null;pending=0;discard=0
        spectrumRequest=null;spectrumReady=false;lastSpectrumMs=0L;SpectrumStatus.clear()
    }
    override fun onFlush(){
        destroy()
        val rate=inputAudioFormat.sampleRate
        if(NativeCore.available&&inputAudioFormat.encoding==C.ENCODING_PCM_16BIT&&inputAudioFormat.channelCount==2&&rate in 8000..192000){
            id=runCatching{NativeDesktopDsp.create(rate)}.getOrDefault(0L)
        }
        delay=maxOf(2,rate.coerceIn(8000,192000)*2/1000)
        discard=delay
        DspStatus.publish(if(id!=0L)"Desktop Rust DSP ready." else "DSP bypassed: native engine or PCM format unavailable.")
        EqualizerStatus.publish(EqStatus(if(id!=0L)"Desktop Rust EQ ready." else "Rust EQ unavailable."))
    }
    private fun update():Boolean{
        val s=config.get()
        if(s==applied)return true
        val e=s.eq;val d=s.dsp
        val ok=runCatching{NativeDesktopDsp.configure(id,e.enabled,e.gains.toFloatArray(),e.noClip,d.limiter,
            d.crossfeed,d.mono,d.balance,d.reverb,d.room)}.getOrDefault(false)
        if(ok){
            applied=s
            EqualizerStatus.publish(EqStatus(if(e.enabled)"Active — desktop Rust 10-band EQ." else "Equalizer disabled.",e.enabled,if(e.enabled)10 else 0))
            DspStatus.publish("Desktop Rust EQ / reverb / stereo / limiter pipeline.")
        }
        return ok
    }
    private fun fail(){
        destroy()
        EqualizerStatus.publish(EqStatus("Native DSP unavailable; bypassed."))
        DspStatus.publish("Native DSP unavailable; normal PCM playback.")
    }
    override fun queueInput(inputBuffer:ByteBuffer){
        val size=inputBuffer.remaining()
        val out=replaceOutputBuffer(size).order(ByteOrder.nativeOrder())
        if(size%4!=0||id==0L||!update()){
            if(id!=0L)fail()
            out.put(inputBuffer);out.flip();return
        }
        val request=SpectrumStatus.request()
        if(request!=spectrumRequest){
            spectrumRequest=request
            spectrumReady=runCatching{
                NativeDesktopDsp.setSpectrum(id,false) &&
                    (!request.active||NativeDesktopDsp.setSpectrum(id,true))
            }.getOrDefault(false)
        }
        inputBuffer.order(ByteOrder.nativeOrder())
        while(inputBuffer.remaining()>=4){
            val n=minOf(samples.size,inputBuffer.remaining()/2)
            for(i in 0 until n)samples[i]=inputBuffer.short
            if(id==0L||!runCatching{NativeDesktopDsp.process(id,samples,n,false)}.getOrDefault(false)){
                fail()
                for(i in 0 until n)out.putShort(samples[i])
                out.put(inputBuffer)
                break
            }
            val frames=n/2
            val skip=minOf(discard,frames)
            discard-=skip
            pending=minOf(delay,pending+frames)
            for(i in skip*2 until n)out.putShort(samples[i])
        }
        val now=android.os.SystemClock.elapsedRealtime()
        if(id!=0L&&request.active&&spectrumReady&&now-lastSpectrumMs>=50L){
            lastSpectrumMs=now
            if(runCatching{NativeDesktopDsp.readSpectrum(id,spectrumBuffer)}.getOrDefault(false))
                SpectrumStatus.publish(request,spectrumBuffer)
        }
        out.flip()
    }
    override fun onQueueEndOfStream(){
        // If shorter than lookahead, skip remaining leading zeros during drain.
        val out=replaceOutputBuffer(pending*4).order(ByteOrder.nativeOrder())
        if(id!=0L&&pending>0){
            var framesLeft=delay
            while(framesLeft>0){
                val frames=minOf(framesLeft,samples.size/2)
                if(!runCatching{NativeDesktopDsp.process(id,samples,frames*2,true)}.getOrDefault(false)){fail();break}
                val skip=minOf(discard,frames);discard-=skip
                for(i in skip*2 until frames*2)out.putShort(samples[i])
                framesLeft-=frames
            }
        }
        pending=0;out.flip()
    }
    override fun onReset(){destroy();DspStatus.publish("Waiting for decoded PCM.");EqualizerStatus.publish(EqStatus())}
    fun close(){store.prefs.unregisterOnSharedPreferenceChangeListener(listener);eq.prefs.unregisterOnSharedPreferenceChangeListener(listener);destroy()}
}
