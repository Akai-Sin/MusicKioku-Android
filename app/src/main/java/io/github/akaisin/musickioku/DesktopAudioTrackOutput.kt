package io.github.akaisin.musickioku

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

/** Native session is owned by the calling worker thread, from create to close. */
internal object NativeMixerTransport {
    external fun create(rate:Int):Boolean
    external fun startLocal(fd:Int,start:Long,len:Long,atMs:Long):Long
    external fun read(out:FloatArray):Int
    external fun close()
}

/** One-shot local source -> Rust Tempo/Mixer/DSP -> stereo float AudioTrack.
 * Not invoked by PlaybackService yet: caller must first own media audio focus,
 * stop the old player, and serialize playback commands on a dedicated worker.
 * No alternate user-facing playback mode or automatic playback is introduced.
 */
internal object DesktopAudioTrackOutput {
    private val running=AtomicBoolean(false)
    fun playLocal(context:Context,uri:Uri,rate:Int,atMs:Long,cancelled:()->Boolean,
        paused:()->Boolean={false},volume:()->Float={1f},onState:(Boolean,Long,Long)->Unit={_,_,_->}):PcmOutputPump.Result {
        check(Looper.myLooper()!=Looper.getMainLooper()){"Audio output must run on a worker"}
        if(cancelled())return PcmOutputPump.Result.CANCELLED
        if(rate !in 8000..192000 || atMs<0 || !NativeCore.available ||
            uri.scheme!="content" || uri.authority !in setOf("media","com.android.providers.media.documents","com.android.externalstorage.documents"))
            return PcmOutputPump.Result.SOURCE_ERROR
        if(!running.compareAndSet(false,true))return PcmOutputPump.Result.OUTPUT_ERROR
        var nativeOpen=false
        var sink:AudioTrack?=null
        try{
            nativeOpen=NativeMixerTransport.create(rate)
            if(!nativeOpen)return PcmOutputPump.Result.SOURCE_ERROR
            val asset=context.contentResolver.openAssetFileDescriptor(uri,"r")?:return PcmOutputPump.Result.SOURCE_ERROR
            val duration=asset.use{
                if(it.length<=0L||it.startOffset<0L)return PcmOutputPump.Result.SOURCE_ERROR
                NativeMixerTransport.startLocal(it.parcelFileDescriptor.fd,it.startOffset,it.length,atMs)
            }
            if(duration<=0)return PcmOutputPump.Result.SOURCE_ERROR
            if(cancelled())return PcmOutputPump.Result.CANCELLED
            val format=AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
            val minimum=AudioTrack.getMinBufferSize(rate,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_FLOAT)
            if(minimum<=0 || minimum>2*1024*1024)return PcmOutputPump.Result.OUTPUT_ERROR
            val bytes=((maxOf(minimum,rate*8/10)+7)/8)*8
            val track=AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                .setAudioFormat(format).setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(bytes).build()
            sink=track
            if(track.state!=AudioTrack.STATE_INITIALIZED)return PcmOutputPump.Result.OUTPUT_ERROR
            if(cancelled())return PcmOutputPump.Result.CANCELLED
            var lastVolume=volume().coerceIn(0f,1f)
            track.setVolume(lastVolume)
            var isPaused=paused()
            var heard=atMs
            // The current transport runs at 1x. Count heard frames, not bytes
            // decoded or queued. Subtract the desktop limiter lookahead.
            val delayFrames=(rate*2/1000).coerceAtLeast(2)
            return PcmOutputPump.run(NativeMixerTransport::read,
                {pcm,offset,count->
                    val v=volume().coerceIn(0f,1f)
                    if(v!=lastVolume){track.setVolume(v);lastVolume=v}
                    track.write(pcm,offset,count,AudioTrack.WRITE_NON_BLOCKING)
                },
                {track.playbackHeadPosition.toLong()},SystemClock::elapsedRealtime,{Thread.sleep(5)},cancelled,
                paused=paused,onPause={p->
                    if(p){if(track.playState==AudioTrack.PLAYSTATE_PLAYING)track.pause()}
                    else track.play()
                    isPaused=p;onState(p,heard,duration)
                },onPlayed={frames->
                    heard=(atMs+(frames-delayFrames).coerceAtLeast(0L)*1000L/rate).coerceAtMost(duration)
                    onState(isPaused,heard,duration)
                })
        }catch(_:InterruptedException){
            Thread.currentThread().interrupt()
            return PcmOutputPump.Result.CANCELLED
        }catch(_:Exception){
            return if(cancelled())PcmOutputPump.Result.CANCELLED else PcmOutputPump.Result.OUTPUT_ERROR
        }catch(_:LinkageError){
            return PcmOutputPump.Result.SOURCE_ERROR
        }finally{
            sink?.let{track->
                runCatching{track.pause()}
                runCatching{track.flush()}
                runCatching{track.release()}
            }
            if(nativeOpen)runCatching{NativeMixerTransport.close()}
            running.set(false)
        }
    }
}
