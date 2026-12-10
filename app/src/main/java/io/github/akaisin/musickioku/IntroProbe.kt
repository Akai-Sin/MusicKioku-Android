package io.github.akaisin.musickioku

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Reads only the first few decoded seconds through the authorized content URI.
 * No credential handling, network URL resolution or persisted audio samples. */
object IntroProbe {
    suspend fun detect(context: Context, uri: Uri): Long {
        if(uri.scheme!="content")return 0L
        val coroutine=currentCoroutineContext()
        val extractor=MediaExtractor()
        var decoder: MediaCodec?=null
        var started=false
        val deadline=SystemClock.elapsedRealtime()+3500L
        try {
            coroutine.ensureActive()
            extractor.setDataSource(context,uri,null)
            val track=(0 until extractor.trackCount).firstOrNull{
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true
            } ?: return 0L
            extractor.selectTrack(track)
            val format=extractor.getTrackFormat(track)
            val mime=format.getString(MediaFormat.KEY_MIME) ?: return 0L
            if(extractor.sampleTime !in 0L..100000L)return 0L
            if(mime=="audio/raw")return 0L // unsupported probe path; normal playback remains
            val codec=MediaCodec.createDecoderByType(mime)
            decoder=codec
            format.setInteger(MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT)
            codec.configure(format,null,null,0)
            codec.start()
            started=true
            var inputEnded=false
            var outputEnded=false
            var detector:IntroSilenceDetector?=null
            var channels=0
            var firstOutput=true
            val info=MediaCodec.BufferInfo()
            while(!outputEnded && SystemClock.elapsedRealtime()<deadline){
                coroutine.ensureActive()
                if(!inputEnded){
                    val index=codec.dequeueInputBuffer(5000L)
                    if(index>=0){
                        val buffer=codec.getInputBuffer(index) ?: return 0L
                        buffer.clear()
                        val timestamp=extractor.sampleTime
                        if(timestamp<0L || timestamp>3500000L){
                            codec.queueInputBuffer(index,0,0,0L,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded=true
                        } else {
                            if(extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED != 0)return 0L
                            val size=extractor.readSampleData(buffer,0)
                            if(size<0){
                                codec.queueInputBuffer(index,0,0,0L,MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                inputEnded=true
                            }else{
                                codec.queueInputBuffer(index,0,size,timestamp,0)
                                extractor.advance()
                            }
                        }
                    }
                }
                val out=codec.dequeueOutputBuffer(info,5000L)
                if(out==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                    val result=codec.outputFormat
                    val rate=result.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels=result.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    val encoding=if(result.containsKey(MediaFormat.KEY_PCM_ENCODING))result.getInteger(MediaFormat.KEY_PCM_ENCODING)else AudioFormat.ENCODING_PCM_16BIT
                    if(rate !in 8000..192000 || channels !in 1..2 || encoding!=AudioFormat.ENCODING_PCM_16BIT)return 0L
                    // A format change after samples were analyzed invalidates the estimate.
                    if(detector!=null)return 0L
                    detector=IntroSilenceDetector(rate,channels)
                }else if(out>=0){
                    try {
                        if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0){
                            if(firstOutput){
                                if(info.presentationTimeUs !in 0L..100000L)return 0L
                                // Preserve extra lead-in for any non-zero decoder timestamp.
                                if(info.presentationTimeUs>0L)return 0L
                                firstOutput=false
                            }
                            val d=detector ?: return 0L
                            val buffer=codec.getOutputBuffer(out) ?: return 0L
                            if(info.offset<0 || info.size<0 || info.offset.toLong()+info.size>buffer.capacity() ||
                                info.size%(channels*2)!=0)return 0L
                            buffer.clear()
                            buffer.position(info.offset)
                            buffer.limit(info.offset+info.size)
                            buffer.order(ByteOrder.nativeOrder())
                            while(buffer.remaining()>=channels*2 && !d.finished){
                                val l=buffer.short.toInt()
                                val r=if(channels==2)buffer.short.toInt() else l
                                d.push(l,r)
                            }
                            if(d.finished)return d.skipMs
                        }
                        outputEnded=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                    } finally { codec.releaseOutputBuffer(out,false) }
                }
            }
            return 0L // timeout, short track, or no reliable onset
        } finally {
            decoder?.let { codec ->
                if(started)runCatching{codec.stop()}
                runCatching{codec.release()}
            }
            extractor.release()
        }
    }
}
