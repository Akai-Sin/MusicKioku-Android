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
class MusicDspProcessor(context: Context): BaseAudioProcessor() {
    private val store=DspSettings(context)
    private val config=AtomicReference(store.load())
    private val listener=SharedPreferences.OnSharedPreferenceChangeListener { _,_ -> config.set(store.load()) }
    private var engine=StereoDsp(48000)
    private var stereo=false
    init { store.prefs.registerOnSharedPreferenceChangeListener(listener) }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if(inputAudioFormat.encoding==C.ENCODING_PCM_16BIT && inputAudioFormat.channelCount==2) inputAudioFormat
        else AudioProcessor.AudioFormat.NOT_SET

    override fun onFlush() {
        stereo=inputAudioFormat.encoding==C.ENCODING_PCM_16BIT && inputAudioFormat.channelCount==2
        engine=StereoDsp(inputAudioFormat.sampleRate.coerceAtLeast(1))
        DspStatus.publish(if(stereo) "Stereo PCM16 pipeline ready." else "DSP bypassed: unsupported PCM format.")
    }
    override fun queueInput(inputBuffer: ByteBuffer) {
        val size=inputBuffer.remaining()
        val out=replaceOutputBuffer(size).order(ByteOrder.nativeOrder())
        val settings=config.get()
        if(!stereo || settings.bypass || size%4!=0) {
            engine.configure(settings)
            if(settings.bypass) engine.reset()
            out.put(inputBuffer)
            DspStatus.publish(if(!stereo || size%4!=0) "DSP bypassed: unsupported PCM buffer." else "DSP bypassed: neutral settings.")
        } else {
            engine.configure(settings)
            inputBuffer.order(ByteOrder.nativeOrder())
            while(inputBuffer.remaining()>=4) {
                engine.process(inputBuffer.short.toInt(),inputBuffer.short.toInt())
                out.putShort(engine.left.toShort());out.putShort(engine.right.toShort())
            }
            DspStatus.publish("Stereo PCM16 DSP active.")
        }
        out.flip()
    }
    override fun onReset() {
        stereo=false
        engine.reset()
        DspStatus.publish("Waiting for decoded PCM.")
    }
    fun close() {
        store.prefs.unregisterOnSharedPreferenceChangeListener(listener)
        DspStatus.publish("Waiting for decoded PCM.")
    }
}
