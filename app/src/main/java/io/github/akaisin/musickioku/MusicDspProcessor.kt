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

object DspStatus {
    private val mutable = MutableStateFlow("Waiting for decoded PCM.")
    val state = mutable.asStateFlow()
    internal fun publish(value: String) { mutable.value=value }
}
class DspSettings(context: Context) {
    internal val prefs=context.applicationContext.getSharedPreferences("pcm_dsp",Context.MODE_PRIVATE)
    fun load()=DspConfig(prefs.getBoolean("limiter",false),prefs.getFloat("preamp",0f),prefs.getFloat("balance",0f)).safe()
    fun save(value: DspConfig) {
        val v=value.safe()
        prefs.edit().putBoolean("limiter",v.limiter).putFloat("preamp",v.preampDb).putFloat("balance",v.balance).apply()
    }
}

/** Media3 PCM16 stereo processing; unsupported channel layouts are passed through. */
@UnstableApi
class MusicDspProcessor(context: Context, private val analysisTap:MixAnalysisTap): BaseAudioProcessor() {
    private val store=DspSettings(context)
    private val config=AtomicReference(store.load())
    private val listener=SharedPreferences.OnSharedPreferenceChangeListener { _,_ -> config.set(store.load()) }
    private var engine=StereoDsp(48000)
    private var lookahead=LookaheadDsp(48000)
    private var stereo=false
    init { store.prefs.registerOnSharedPreferenceChangeListener(listener) }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if(inputAudioFormat.encoding==C.ENCODING_PCM_16BIT && inputAudioFormat.channelCount==2) inputAudioFormat
        else AudioProcessor.AudioFormat.NOT_SET

    override fun onFlush() {
        stereo=inputAudioFormat.encoding==C.ENCODING_PCM_16BIT && inputAudioFormat.channelCount==2
        engine=StereoDsp(inputAudioFormat.sampleRate.coerceAtLeast(1))
        lookahead=LookaheadDsp(inputAudioFormat.sampleRate)
        analysisTap.flush(inputAudioFormat.sampleRate)
        DspStatus.publish(if(stereo) "Stereo PCM16 pipeline ready." else "DSP bypassed: unsupported PCM format.")
    }
    private fun drain(out: ByteBuffer) {
        while(lookahead.pop()) {
            out.putShort(lookahead.left.toShort())
            out.putShort(lookahead.right.toShort())
        }
        lookahead.reset()
    }
    override fun queueInput(inputBuffer: ByteBuffer) {
        if(stereo)analysisTap.observe(inputBuffer)
        val size=inputBuffer.remaining()
        val settings=config.get()
        val out=replaceOutputBuffer(size+lookahead.pendingFrames*4).order(ByteOrder.nativeOrder())
        if(!stereo || size%4!=0 || !settings.limiter) {
            // Drain previously accepted frames in order before switching to direct PCM.
            drain(out)
            engine.configure(settings.copy(limiter=false))
            if(!stereo || size%4!=0 || settings.bypass) {
                out.put(inputBuffer)
                engine.reset()
                DspStatus.publish(if(!stereo || size%4!=0) "DSP bypassed: unsupported PCM buffer." else "DSP bypassed: neutral settings.")
            } else {
                inputBuffer.order(ByteOrder.nativeOrder())
                while(inputBuffer.remaining()>=4) {
                    engine.process(inputBuffer.short.toInt(),inputBuffer.short.toInt())
                    out.putShort(engine.left.toShort());out.putShort(engine.right.toShort())
                }
                DspStatus.publish("Stereo PCM16 preamp / balance active.")
            }
        } else {
            lookahead.configure(settings)
            inputBuffer.order(ByteOrder.nativeOrder())
            while(inputBuffer.remaining()>=4) {
                if(lookahead.push(inputBuffer.short.toInt(),inputBuffer.short.toInt())) {
                    out.putShort(lookahead.left.toShort());out.putShort(lookahead.right.toShort())
                }
            }
            DspStatus.publish("Stereo PCM16 limiter active — 2 ms lookahead.")
        }
        out.flip()
    }
    override fun onQueueEndOfStream() {
        val out=replaceOutputBuffer(lookahead.pendingFrames*4).order(ByteOrder.nativeOrder())
        drain(out)
        out.flip()
    }
    override fun onReset() {
        stereo=false
        analysisTap.invalidate()
        engine.reset()
        lookahead.reset()
        DspStatus.publish("Waiting for decoded PCM.")
    }
    fun close() {
        store.prefs.unregisterOnSharedPreferenceChangeListener(listener)
        DspStatus.publish("Waiting for decoded PCM.")
    }
}
