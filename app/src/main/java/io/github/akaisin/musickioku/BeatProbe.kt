package io.github.akaisin.musickioku

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import java.nio.ByteOrder
import kotlin.math.abs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Bounded, read-only local decoder. Returns no grid on unsupported formats,
 * timestamp discontinuities, weak periodicity, or incomplete analysis. */
object BeatProbe {
    suspend fun detect(context:Context,uri:Uri,startMs:Long):BeatGrid? {
        if(uri.scheme!="content" || startMs !in 0L..86_400_000L)return null
        val coroutine=currentCoroutineContext()
        val extractor=MediaExtractor()
        var decoder:MediaCodec?=null
        var started=false
        val deadline=SystemClock.elapsedRealtime()+4500L
        val startUs=startMs*1000L
        val endUs=startUs+11_000_000L
        try{
            coroutine.ensureActive()
            extractor.setDataSource(context,uri,null)
            val track=(0 until extractor.trackCount).firstOrNull{
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/")==true
            }?:return null
            extractor.selectTrack(track)
            val format=extractor.getTrackFormat(track)
            val mime=format.getString(MediaFormat.KEY_MIME)?:return null
            if(mime=="audio/raw")return null
            if(startMs>0)extractor.seekTo(startUs,MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            if(extractor.sampleTime<0 || extractor.sampleTime<startUs-2_000_000L || extractor.sampleTime>startUs+100_000L)return null
            val codec=MediaCodec.createDecoderByType(mime)
            decoder=codec
            format.setInteger(MediaFormat.KEY_PCM_ENCODING,AudioFormat.ENCODING_PCM_16BIT)
            codec.configure(format,null,null,0);codec.start();started=true
            var inputEnded=false
            var outputEnded=false
            var collector:BeatWindowCollector?=null
            var channels=0
            var rate=0
            var originUs=-1L
            var expectedUs=-1L
            val info=MediaCodec.BufferInfo()
            while(!outputEnded && SystemClock.elapsedRealtime()<deadline){
                coroutine.ensureActive()
                if(!inputEnded){
                    val i=codec.dequeueInputBuffer(5000L)
                    if(i>=0){
                        val buffer=codec.getInputBuffer(i)?:return null
                        buffer.clear()
                        val pts=extractor.sampleTime
                        if(pts<0 || pts>endUs){
                            codec.queueInputBuffer(i,0,0,0L,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputEnded=true
                        }else{
                            if(extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED!=0)return null
                            val size=extractor.readSampleData(buffer,0)
                            if(size<0){
                                codec.queueInputBuffer(i,0,0,0L,MediaCodec.BUFFER_FLAG_END_OF_STREAM);inputEnded=true
                            }else{
                                codec.queueInputBuffer(i,0,size,pts,0);extractor.advance()
                            }
                        }
                    }
                }
                val out=codec.dequeueOutputBuffer(info,5000L)
                if(out==MediaCodec.INFO_OUTPUT_FORMAT_CHANGED){
                    if(collector!=null)return null
                    val fmt=codec.outputFormat
                    rate=fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels=fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    val encoding=if(fmt.containsKey(MediaFormat.KEY_PCM_ENCODING))fmt.getInteger(MediaFormat.KEY_PCM_ENCODING)else AudioFormat.ENCODING_PCM_16BIT
                    if(rate !in 8000..192000 || rate%40!=0 || channels !in 1..2 || encoding!=AudioFormat.ENCODING_PCM_16BIT)return null
                    collector=BeatWindowCollector(rate,channels)
                }else if(out>=0){
                    try{
                        if(info.size>0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG==0){
                            val d=collector?:return null
                            val b=codec.getOutputBuffer(out)?:return null
                            if(info.offset<0 || info.size<0 || info.offset.toLong()+info.size>b.capacity() || info.size%(channels*2)!=0)return null
                            val pts=info.presentationTimeUs
                            val frames=info.size/(channels*2)
                            if(pts<0 || (expectedUs>=0 && abs(pts-expectedUs)>20_000L))return null
                            expectedUs=pts+frames*1_000_000L/rate
                            b.clear();b.position(info.offset);b.limit(info.offset+info.size);b.order(ByteOrder.nativeOrder())
                            for(i in 0 until frames){
                                val l=b.short.toInt();val r=if(channels==2)b.short.toInt()else l
                                val sampleUs=pts+i*1_000_000L/rate
                                if(sampleUs<startUs)continue
                                if(originUs<0L)originUs=sampleUs
                                d.push(l,r)
                                if(d.full)return BeatGridMath.estimate(d.values(),originUs/1000L)
                            }
                        }
                        outputEnded=info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM!=0
                    }finally{codec.releaseOutputBuffer(out,false)}
                }
            }
            return if(outputEnded && originUs>=0L)collector?.let{BeatGridMath.estimate(it.values(),originUs/1000L)}else null
        }finally{
            decoder?.let{c->if(started)runCatching{c.stop()};runCatching{c.release()}}
            extractor.release()
        }
    }
}
