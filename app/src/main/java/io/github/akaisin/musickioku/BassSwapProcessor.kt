package io.github.akaisin.musickioku

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicInteger

/** One independent instance per player. Only the audio thread owns filter state. */
@UnstableApi
class BassSwapProcessor:BaseAudioProcessor(){
    private val target=AtomicInteger(1f.toRawBits())
    @Volatile var supported=false
        private set
    private var filter=BassBandFilter(48000)

    fun setBassGain(value:Float){
        val v=if(value.isFinite())value.coerceIn(0f,1f)else 1f
        target.set(v.toRawBits())
    }
    private fun gain()=Float.fromBits(target.get())
    override fun onConfigure(inputAudioFormat:AudioProcessor.AudioFormat):AudioProcessor.AudioFormat =
        if(inputAudioFormat.encoding==C.ENCODING_PCM_16BIT && inputAudioFormat.channelCount==2 &&
            inputAudioFormat.sampleRate in 8000..384000)inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET
    override fun onFlush(){
        supported=inputAudioFormat.encoding==C.ENCODING_PCM_16BIT && inputAudioFormat.channelCount==2 &&
            inputAudioFormat.sampleRate in 8000..384000
        filter=BassBandFilter(inputAudioFormat.sampleRate,gain())
    }
    override fun queueInput(inputBuffer:ByteBuffer){
        val size=inputBuffer.remaining()
        val out=replaceOutputBuffer(size).order(ByteOrder.nativeOrder())
        if(!supported || size%4!=0){
            supported=false
            out.put(inputBuffer)
        }else{
            filter.setTarget(gain())
            inputBuffer.order(ByteOrder.nativeOrder())
            while(inputBuffer.remaining()>=4){
                filter.process(inputBuffer.short.toInt(),inputBuffer.short.toInt())
                out.putShort(filter.left.toShort());out.putShort(filter.right.toShort())
            }
        }
        out.flip()
    }
    override fun onReset(){supported=false;filter=BassBandFilter(48000,gain())}
}
