package io.github.akaisin.musickioku

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.media.AudioTrack
import android.net.Uri
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.RequiresApi

/** Strict raw local output, selected by PlaybackService only after preflight.
 * No volume processing, tempo, fade, mixing or resampling in the app.
 * Caller must hold media focus, stop Media3 and serialize worker commands.
 * A confirmed Android mixer preference is NOT a measured DAC bitstream. */
internal object RawAudioTrackOutput {
    fun hasExactProfile(context:Context,selectedId:Int,rate:Int):Boolean =
        Build.VERSION.SDK_INT>=34&&runCatching{Api34.hasExactProfile(context,selectedId,rate)}.getOrDefault(false)
    fun playLocal(context:Context,uri:Uri,atMs:Long,selectedId:Int,
        cancelled:()->Boolean,paused:()->Boolean={false},
        onState:(Boolean,Long,Long)->Unit={_,_,_->}):PcmOutputPump.Result {
        check(Looper.myLooper()!=Looper.getMainLooper()){"Audio output must run on a worker"}
        if(cancelled())return PcmOutputPump.Result.CANCELLED
        if(Build.VERSION.SDK_INT<34||selectedId<=0||atMs<0||!NativeCore.available||
            !SourceCompatibility.localCandidate(uri.scheme,uri.authority))return PcmOutputPump.Result.SOURCE_ERROR
        if(!NativeOutputLease.acquire())return PcmOutputPump.Result.OUTPUT_ERROR
        try{return Api34.play(context,uri,atMs,selectedId,cancelled,paused,onState)}
        finally{NativeOutputLease.release()}
    }
    @RequiresApi(34)
    private object Api34 {
        private fun usbDevices(manager:AudioManager)=manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter{
            it.type==AudioDeviceInfo.TYPE_USB_DEVICE||it.type==AudioDeviceInfo.TYPE_USB_HEADSET||
                it.type==AudioDeviceInfo.TYPE_USB_ACCESSORY
        }
        fun hasExactProfile(context:Context,selectedId:Int,rate:Int):Boolean{
            if(RawPcmPolicy.descriptor(rate,2)==null)return false
            val manager=context.getSystemService(AudioManager::class.java)?:return false
            val attrs=AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            val devices=usbDevices(manager)
            if(!RawOutputGuard.eligible(selectedId,devices.map{it.id},manager.getAudioDevicesForAttributes(attrs).map{it.id}))return false
            val device=devices.firstOrNull{it.id==selectedId}?:return false
            return manager.getSupportedMixerAttributes(device).any{
                it.mixerBehavior==AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT&&
                    it.format.encoding==AudioFormat.ENCODING_PCM_FLOAT&&it.format.sampleRate==rate&&
                    it.format.channelCount==2&&it.format.channelMask==AudioFormat.CHANNEL_OUT_STEREO
            }
        }
        fun play(context:Context,uri:Uri,atMs:Long,selectedId:Int,
            cancelled:()->Boolean,paused:()->Boolean,
            onState:(Boolean,Long,Long)->Unit):PcmOutputPump.Result {
            var nativeOpen=false
            var sink:AudioTrack?=null
            var lease:RawUsbLease?=null
            var reported=false
            try{
                val manager=context.getSystemService(AudioManager::class.java)?:return PcmOutputPump.Result.OUTPUT_ERROR
                val attrs=AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
                val asset=context.contentResolver.openAssetFileDescriptor(uri,"r")?:return PcmOutputPump.Result.SOURCE_ERROR
                val duration=asset.use{
                    if(it.length<=0L||it.startOffset<0L)return PcmOutputPump.Result.SOURCE_ERROR
                    NativeRawTransport.openLocal(it.parcelFileDescriptor.fd,it.startOffset,it.length,atMs)
                        .also{d->nativeOpen=d>0}
                }
                if(duration<=atMs)return PcmOutputPump.Result.SOURCE_ERROR
                val rate=NativeRawTransport.sampleRate()
                val pcm=RawPcmPolicy.descriptor(rate,2)?:return PcmOutputPump.Result.SOURCE_ERROR
                if(cancelled())return PcmOutputPump.Result.CANCELLED
                // A Pause can arrive while the decoder is opening. Do not
                // claim a mixer profile if playback is no longer requested.
                if(paused()){
                    onState(true,atMs,duration);return PcmOutputPump.Result.PAUSED_RELEASED
                }
                val device=usbDevices(manager).firstOrNull{it.id==selectedId}?:return PcmOutputPump.Result.DEVICE_LOST
                val owned=RawUsbLease(manager,attrs,device);lease=owned
                if(!owned.eligible())return PcmOutputPump.Result.DEVICE_LOST
                if(!owned.acquire(pcm))return PcmOutputPump.Result.OUTPUT_ERROR
                if(cancelled())return PcmOutputPump.Result.CANCELLED
                if(paused()){
                    onState(true,atMs,duration);return PcmOutputPump.Result.PAUSED_RELEASED
                }
                val format=AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build()
                val minimum=AudioTrack.getMinBufferSize(rate,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_FLOAT)
                if(minimum<=0||minimum>2*1024*1024)return PcmOutputPump.Result.OUTPUT_ERROR
                val bytes=((maxOf(minimum,rate*8/10)+7)/8)*8
                val track=AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(format)
                    .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(bytes).build()
                sink=track
                if(track.state!=AudioTrack.STATE_INITIALIZED||track.sampleRate!=rate||
                    track.channelCount!=2||track.audioFormat!=AudioFormat.ENCODING_PCM_FLOAT||
                    track.setVolume(1f)!=AudioTrack.SUCCESS)return PcmOutputPump.Result.OUTPUT_ERROR
                AudioOutputStatus.sinkInput(pcm)
                AudioTrackStatus.publish(AudioTrackStats(track=AudioTrackReport(pcm,AudioFormat.CHANNEL_OUT_STEREO,
                    track.bufferSizeInFrames*8,false,false)));reported=true
                var position=atMs
                var isPaused=paused()
                var confirmed=false
                var deadline=0L
                var lastCheck=-250L
                var valid=false
                var routeLost=false
                fun profileValid():Boolean{
                    val now=SystemClock.elapsedRealtime()
                    if(now-lastCheck>=100L){
                        lastCheck=now
                        valid=owned.eligible()&&owned.confirmed()
                    }
                    return valid
                }
                val result=PcmOutputPump.run(NativeRawTransport::read,
                    {samples,offset,count->
                        val actual=track.routedDevice?.id
                        if(actual==null&&!confirmed&&SystemClock.elapsedRealtime()<deadline&&profileValid()){
                            // Some devices report the route only after play().
                            // Never send PCM before the selected route is confirmed.
                            0
                        }else if(!RawOutputGuard.mayWrite(selectedId,actual,profileValid(),true)){
                            routeLost=true;AudioTrack.ERROR_DEAD_OBJECT
                        }else{
                            confirmed=true
                            track.write(samples,offset,count,AudioTrack.WRITE_NON_BLOCKING)
                        }
                    },{track.playbackHeadPosition.toLong()},SystemClock::elapsedRealtime,{Thread.sleep(5)},cancelled,
                    paused=paused,onPause={p->
                        if(p){if(track.playState==AudioTrack.PLAYSTATE_PLAYING)track.pause()}
                        else{confirmed=false;deadline=SystemClock.elapsedRealtime()+250;track.play()}
                        isPaused=p;onState(p,position,duration)
                    },onPlayed={frames->
                        position=RawOutputGuard.playedPosition(atMs,frames,rate,duration)
                        onState(isPaused,position,duration)
                    },control={
                        if(!profileValid()||(confirmed&&!paused()&&track.routedDevice?.id!=selectedId)){
                            routeLost=true;PcmOutputPump.Control.ERROR
                        }else PcmOutputPump.Control.NONE
                    },deviceLost={it==AudioTrack.ERROR_DEAD_OBJECT},releaseOnPause=true)
                return if(routeLost&&!cancelled())PcmOutputPump.Result.DEVICE_LOST else result
            }catch(_:InterruptedException){
                Thread.currentThread().interrupt();return PcmOutputPump.Result.CANCELLED
            }catch(_:LinkageError){
                return PcmOutputPump.Result.SOURCE_ERROR
            }catch(_:Exception){
                return if(cancelled())PcmOutputPump.Result.CANCELLED else PcmOutputPump.Result.OUTPUT_ERROR
            }finally{
                sink?.let{track->
                    runCatching{track.pause()};runCatching{track.flush()};runCatching{track.release()}
                }
                if(nativeOpen)runCatching{NativeRawTransport.close()}
                lease?.close()
                if(reported){AudioTrackStatus.publish(AudioTrackStats());AudioOutputStatus.sinkInput(null)}
            }
        }
        /** Never replace an existing preference. Clear only the profile installed
         * by this lease, after the sink has been released. */
        private class RawUsbLease(private val manager:AudioManager,private val attrs:AudioAttributes,
            private val device:AudioDeviceInfo){
            private var owned:AudioMixerAttributes?=null
            fun eligible():Boolean=runCatching{
                RawOutputGuard.eligible(UsbMixerStatus.request.value,usbDevices(manager).map{it.id},
                    manager.getAudioDevicesForAttributes(attrs).map{it.id})&&UsbMixerStatus.request.value==device.id
            }.getOrDefault(false)
            fun acquire(pcm:PcmDescriptor):Boolean{
                if(!eligible()||manager.getPreferredMixerAttributes(attrs,device)!=null)return false
                val profile=manager.getSupportedMixerAttributes(device).firstOrNull{
                    it.mixerBehavior==AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT&&
                        it.format.encoding==AudioFormat.ENCODING_PCM_FLOAT&&
                        it.format.sampleRate==pcm.rate&&it.format.channelCount==2&&
                        it.format.channelMask==AudioFormat.CHANNEL_OUT_STEREO
                }?:return false
                if(!manager.setPreferredMixerAttributes(attrs,device,profile))return false
                owned=profile
                val ok=confirmed()
                if(ok)UsbMixerStatus.publish("Exact float mixer preference accepted; actual DAC bits unverified.",pcm.label())
                return ok
            }
            fun confirmed():Boolean=runCatching{
                owned?.let{manager.getPreferredMixerAttributes(attrs,device)==it}==true
            }.getOrDefault(false)
            fun close(){
                val profile=owned?:return
                val cleared=runCatching{
                    if(usbDevices(manager).none{it.id==device.id})true
                    else if(manager.getPreferredMixerAttributes(attrs,device)!=profile)true
                    else manager.clearPreferredMixerAttributes(attrs,device)
                }.getOrDefault(false)
                owned=null
                UsbMixerStatus.publish(if(cleared)"Raw output stopped; owned mixer preference released."
                    else "Could not clear raw USB mixer preference; disconnect DAC or retry.")
            }
        }
    }
}
