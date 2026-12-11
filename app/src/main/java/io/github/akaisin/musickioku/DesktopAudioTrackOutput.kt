package io.github.akaisin.musickioku

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.Looper
import android.os.SystemClock
import java.net.URI
import java.util.concurrent.Executors

/** Native session is owned by the calling worker thread, from create to close. */
internal object NativeMixerTransport {
    external fun create(rate:Int):Boolean
    external fun startLocal(fd:Int,start:Long,len:Long,atMs:Long):Long
    // Internal worker entry point. Caller retains and cancels HttpRangeSession.
    external fun startRangeFlac(handle:Long,atMs:Long):Long
    external fun startOnline(handle:Long,format:Int,starts:DoubleArray,durationMs:Long,atMs:Long):Long
    external fun read(out:FloatArray):Int
    // Internal next-source API, invoked on the output worker.
    external fun prepareNextLocal(expected:Long,fd:Int,start:Long,len:Long,atMs:Long,fadeMs:Int,automix:Boolean,hold:Boolean,triggerMs:Long):Long
    // Stage on a preparation worker; adopt on the output worker only.
    // The caller owns the HTTP cancellation handle throughout.
    external fun stageNextRangeFlac(handle:Long):Long
    external fun adoptNextRangeFlac(expected:Long,handle:Long):Long
    external fun discardNextRangeFlac(handle:Long)
    external fun clearNext(expected:Long):Boolean
    external fun replaceManualLocal(expected:Long,fd:Int,start:Long,len:Long,atMs:Long,playing:Boolean,fadeMs:Int,automix:Boolean,hold:Boolean,forceQuick:Boolean):Long
    external fun generation():Long
    external fun transitionFrame():Long
    external fun setTempo(speed:Float,keepPitch:Boolean,semitones:Int):Boolean
    external fun setHush(on:Boolean):Boolean
    // Replacement seek, executed only by the output worker.
    external fun replaceSeekLocal(expected:Long,fd:Int,start:Long,len:Long,atMs:Long,playing:Boolean):Long
    external fun positionMs():Long
    external fun configureDsp(enabled:Boolean,gains:FloatArray,noClip:Boolean,limit:Boolean,crossfeed:Int,mono:Boolean,balance:Int,reverb:Int,room:Int):Boolean
    external fun setSpectrum(on:Boolean):Boolean
    external fun readSpectrum(out:FloatArray):Boolean
    external fun close()
}

internal data class NextLocalOffer(val requestId:Long,val generation:Long,val uid:Long,val uri:Uri,
    val cue:CueAnalysis?=null,val speed:Float=1f,val fullPreload:Boolean=false)

/** Local and authorized HTTPS sources -> Rust Tempo/Mixer/DSP -> one stereo float AudioTrack.
 * PlaybackService's compatible local path: caller must first own media audio focus,
 * stop the old player, and serialize playback commands on a dedicated worker.
 * No alternate user-facing playback mode or automatic playback is introduced.
 */
internal object DesktopAudioTrackOutput {
    fun playLocal(context:Context,uri:Uri,rate:Int,atMs:Long,cancelled:()->Boolean,
        paused:()->Boolean={false},hardPause:()->Boolean={false},volume:()->Float={1f},
        tempo:()->RustTempoRequest={RustTempoRequest()},effects:()->RustEffects={RustEffects(EqConfig(),DesktopDspSettings())},trackUid:Long=0,nextOffer:()->NextLocalOffer?={null},seekRequest:()->SeekMailbox.Request<Uri>?={null},manualRequest:()->ManualMailbox.Request<Uri>?={null},onManualRejected:(ManualMailbox.Request<Uri>)->Unit={},onRoute:(Int)->Unit={},onState:(Boolean,HandoffClock.Heard)->Unit={_,_->}):PcmOutputPump.Result =
        play(context,uri,rate,atMs,cancelled,paused,hardPause,volume,tempo,effects,trackUid,nextOffer,
            seekRequest,manualRequest,onManualRejected,onRoute,onState,null,null,null)

    /** Online output can stage one next FLAC on a separate worker.
     * The request owner cancels both HTTP sessions, even during decoder I/O.
     * Explicit seeks still reopen the session; no raw USB or online overlap.
     */
    fun playOnline(context:Context,uri:URI,format:DirectAudioSource.Format,rate:Int,atMs:Long,cancellation:RangeCancellation,
        paused:()->Boolean={false},hardPause:()->Boolean={false},volume:()->Float={1f},
        tempo:()->RustTempoRequest={RustTempoRequest()},effects:()->RustEffects={RustEffects(EqConfig(),DesktopDspSettings())},
        trackUid:Long=0,onRoute:(Int)->Unit={},onState:(Boolean,HandoffClock.Heard)->Unit={_,_->},
        nextOffer:()->NextLocalOffer?={null}):PcmOutputPump.Result {
        try{
            val result=play(context,Uri.parse(uri.toString()),rate,atMs,{!cancellation.active()},paused,hardPause,
                volume,tempo,effects,trackUid,nextOffer,{null},{null},{},onRoute,onState,uri,format,cancellation)
            return if(!cancellation.active())PcmOutputPump.Result.CANCELLED else result
        }finally{cancellation.close()}
    }

    private fun play(context:Context,uri:Uri,rate:Int,atMs:Long,cancelled:()->Boolean,
        paused:()->Boolean,hardPause:()->Boolean,volume:()->Float,tempo:()->RustTempoRequest,
        effects:()->RustEffects,trackUid:Long,nextOffer:()->NextLocalOffer?,seekRequest:()->SeekMailbox.Request<Uri>?,
        manualRequest:()->ManualMailbox.Request<Uri>?,onManualRejected:(ManualMailbox.Request<Uri>)->Unit,
        onRoute:(Int)->Unit,onState:(Boolean,HandoffClock.Heard)->Unit,rangeUri:URI?,onlineFormat:DirectAudioSource.Format?,
        rangeOwner:RangeCancellation?):PcmOutputPump.Result {
        check(Looper.myLooper()!=Looper.getMainLooper()){"Audio output must run on a worker"}
        if(cancelled())return PcmOutputPump.Result.CANCELLED
        if(rate !in 8000..192000 || atMs<0 || !NativeCore.available ||
            (rangeUri==null&&!SourceCompatibility.localCandidate(uri.scheme,uri.authority)) ||
            (rangeUri!=null&&(rangeOwner==null||onlineFormat==null)))
            return PcmOutputPump.Result.SOURCE_ERROR
        if(!NativeOutputLease.acquire())return PcmOutputPump.Result.OUTPUT_ERROR
        var nativeOpen=false
        var sink:AudioTrack?=null
        val owners=if(rangeUri!=null)RangeHandoffOwners() else null
        // Only the preparation worker may open a speculative decoder.
        val prepareWorker=if(owners!=null)Executors.newSingleThreadExecutor{r->
            Thread(r,"MusicKioku-NextFLAC").apply{isDaemon=true}
        }else null
        val cleanupWorker=if(owners!=null)Executors.newSingleThreadExecutor{r->
            Thread(r,"MusicKioku-NextCleanup").apply{isDaemon=true}
        }else null
        class RangeCandidate(val offer:NextLocalOffer,val owner:RangeCancellation){
            @Volatile var handle=0L
            @Volatile var length=0L // 0=pending, negative=failed
            @Volatile var discarded=false
        }
        var rangeCandidate:RangeCandidate?=null
        fun retire(owner:RangeCancellation){
            cleanupWorker?.execute{owner.close()}
        }
        fun discardStage(candidate:RangeCandidate){
            candidate.discarded=true
            val h=candidate.handle
            if(h>0)runCatching{NativeMixerTransport.discardNextRangeFlac(h)}
            owners?.discard(candidate.owner)?.let{retire(it)}
        }
        try{
            if(owners!=null&&rangeOwner?.attach(owners)!=true)return PcmOutputPump.Result.CANCELLED
            nativeOpen=NativeMixerTransport.create(rate)
            if(!nativeOpen)return PcmOutputPump.Result.SOURCE_ERROR
            var appliedTempo=tempo()
            if(!NativeMixerTransport.setTempo(appliedTempo.speed,appliedTempo.keepPitch,appliedTempo.semitones))return PcmOutputPump.Result.SOURCE_ERROR
            val duration=if(rangeUri!=null){
                val owner=owners?.initial?:return PcmOutputPump.Result.SOURCE_ERROR
                startOnline(rangeUri,onlineFormat?:return PcmOutputPump.Result.SOURCE_ERROR,owner,atMs)
            }else{
                val asset=context.contentResolver.openAssetFileDescriptor(uri,"r")?:return PcmOutputPump.Result.SOURCE_ERROR
                asset.use{
                    if(it.length<=0L||it.startOffset<0L)return PcmOutputPump.Result.SOURCE_ERROR
                    NativeMixerTransport.startLocal(it.parcelFileDescriptor.fd,it.startOffset,it.length,atMs)
                }
            }
            if(cancelled())return PcmOutputPump.Result.CANCELLED
            if(duration<=0)return PcmOutputPump.Result.SOURCE_ERROR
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
            val pcmFormat=PcmDescriptor(rate,2,"PCM float32")
            AudioOutputStatus.sinkInput(pcmFormat)
            AudioTrackStatus.publish(AudioTrackStats(track=AudioTrackReport(pcmFormat,AudioFormat.CHANNEL_OUT_STEREO,track.bufferSizeInFrames*8,false,false)))
            if(cancelled())return PcmOutputPump.Result.CANCELLED
            var lastVolume=volume().coerceIn(0f,1f)
            track.setVolume(lastVolume)
            var lastRoutePoll=-250L
            var reportedRoute:Int?=null
            fun sampleRoute(){
                val now=SystemClock.elapsedRealtime()
                if(now-lastRoutePoll<250L)return
                lastRoutePoll=now
                // getRoutedDevice is an actual AudioTrack route, not the
                // anticipated route or a measurement of DAC format.
                val id=runCatching{track.routedDevice?.id}.getOrNull()
                if(id!=null&&id>0&&id!=reportedRoute){reportedRoute=id;onRoute(id)}
            }
            var isPaused=paused()
            var clock=HandoffClock(trackUid,atMs,duration,(rate*2/1000).coerceAtLeast(2))
            var heard=clock.heard(0)
            var generation=1L
            var nativeOrigin=0L
            var currentUri=uri
            var attempted:NextLocalOffer?=null
            data class Prepared(val offer:NextLocalOffer,val length:Long,val lead:Long)
            var prepared:Prepared?=null
            var sourceDuration=duration
            var hushed=false
            var appliedEffects:RustEffects?=null
            var spectrumRequest:SpectrumStatus.Request?=null
            var spectrumReady=false
            var lastSpectrumMs=0L
            val spectrum=FloatArray(24)
            fun clearRangeNext():Boolean{
                val candidate=rangeCandidate?:return true
                if(prepared!=null&&!NativeMixerTransport.clearNext(generation))return false
                prepared=null
                rangeCandidate=null
                discardStage(candidate)
                PreloadStatus.publish(PreloadReport("Online next-track preparation cleared."))
                return true
            }
            fun syncRangeNext():Boolean{
                val group=owners?:return false
                val worker=prepareWorker?:return false
                val desired=if(!hushed&&!paused()&&generation==heard.generation)
                    nextOffer()?.takeIf{it.generation==generation} else null
                val existing=rangeCandidate
                if(existing!=null&&existing.offer!=desired){
                    if(!clearRangeNext())return false
                }
                if(desired==null){
                    attempted=null
                    PreloadStatus.publish(PreloadReport("Waiting for eligible online next track."))
                    return true
                }
                val candidate=rangeCandidate
                if(candidate!=null){
                    if(prepared!=null){
                        // A speculative transport can fail after its decoder
                        // was queued. Until the native generation commits,
                        // discard only that candidate and let normal EOF
                        // selection reopen the next track if necessary.
                        if(!candidate.owner.active()||!NativeRangeTransport.alive(candidate.handle))
                            return clearRangeNext()
                        return true
                    }
                    if(candidate.length==0L)return true
                    if(candidate.length<0||!candidate.owner.active()){
                        if(!clearRangeNext())return false
                        PreloadStatus.publish(PreloadReport("Online preload skipped; normal next-track playback."))
                        return true
                    }
                    val length=NativeMixerTransport.adoptNextRangeFlac(generation,candidate.handle)
                    if(length<=0){
                        if(!clearRangeNext())return false
                        return true
                    }
                    prepared=Prepared(desired,length,0)
                    PreloadStatus.publish(PreloadReport("Online next decoder ready for gapless handoff."))
                    return true
                }
                if(attempted==desired)return true
                attempted=desired
                val url=runCatching{URI(desired.uri.toString())}.getOrNull()
                    ?.takeIf{it.scheme=="https"&&it.host!=null&&it.userInfo==null&&it.fragment==null}
                    ?:return true
                val owner=RangeCancellation()
                if(!group.adopt(owner)){retire(owner);return !cancelled()}
                val pending=RangeCandidate(desired,owner)
                rangeCandidate=pending
                PreloadStatus.publish(PreloadReport(if(desired.fullPreload)
                    "Preparing online next track; bounded RAM preload." else "Preparing online gapless head."))
                worker.execute{
                    try{
                        if(pending.discarded||!owner.active())return@execute
                        val stream=HttpRangeSession.openPreload(url,owner,full=desired.fullPreload)?:return@execute
                        pending.handle=stream.handle
                        // A slow next source must not stall the current renderer.
                        if(!pending.discarded&&owner.active()&&stream.warmHead()){
                            val length=NativeMixerTransport.stageNextRangeFlac(stream.handle)
                            if(length>0&&!pending.discarded&&owner.active()){
                                pending.length=length
                                return@execute
                            }
                        }
                    }catch(_:Exception){}catch(_:LinkageError){}
                    finally{
                        // A cancellation can race a successful native stage.
                        if(pending.discarded||!owner.active()||pending.length<=0){
                            val h=pending.handle
                            if(h>0)runCatching{NativeMixerTransport.discardNextRangeFlac(h)}
                            pending.length=-1
                        }
                    }
                }
                return true
            }
            fun syncNext():Boolean{
                // Limit render-ahead to one handoff. Wait until the next song
                // is actually heard before preparing another one.
                if(rangeUri!=null)return syncRangeNext()
                if(hushed||paused()||generation!=heard.generation)return true
                val desired=nextOffer()?.takeIf{it.generation==generation}
                if(desired==attempted)return true
                if(prepared!=null&&!NativeMixerTransport.clearNext(generation))return false
                prepared=null;attempted=desired
                if(desired==null||!SourceCompatibility.localCandidate(desired.uri.scheme,desired.uri.authority))return true
                val schedule=desired.cue?.let{
                    CuePlanner.schedule(sourceDuration,NativeMixerTransport.positionMs(),tempo().speed,it)
                }
                fun prepare(s:CueSchedule?):Long=try{
                    context.contentResolver.openAssetFileDescriptor(desired.uri,"r")?.use{
                        if(it.length<=0L||it.startOffset<0L)-1L
                        else NativeMixerTransport.prepareNextLocal(generation,it.parcelFileDescriptor.fd,it.startOffset,it.length,
                            s?.leadMs?:0L,s?.fadeMs?:0,s?.auto?:false,s?.hold?:false,s?.triggerMs?:0L)
                    }?:-1L
                }catch(_:Exception){-1L}
                var used=schedule
                var length=prepare(used)
                if(length<=0&&used!=null){used=null;length=prepare(null)}
                if(cancelled())return false
                if(length>0){
                    if(nextOffer()!=desired){
                        if(!NativeMixerTransport.clearNext(generation))return false
                    }else prepared=Prepared(desired,length,used?.leadMs?:0L)
                }
                return true
            }
            fun readPcm(pcm:FloatArray):Int{
                if(!syncNext())return -1
                val t=tempo()
                if(t!=appliedTempo){
                    if(!NativeMixerTransport.setTempo(t.speed,t.keepPitch,t.semitones))return -1
                    appliedTempo=t
                }
                val config=effects()
                if(config!=appliedEffects){
                    val e=config.eq;val d=config.dsp
                    if(!NativeMixerTransport.configureDsp(e.enabled,EqualizerCurves.normalize(e.gains).toFloatArray(),
                        e.noClip,d.limiter,d.crossfeed,d.mono,d.balance,d.reverb,d.room))return -1
                    appliedEffects=config
                    DspStatus.publish("Desktop Rust DSP · float PCM")
                    EqualizerStatus.publish(EqStatus(if(e.enabled)"Desktop Rust equalizer active." else "Equalizer disabled."))
                }
                val request=SpectrumStatus.request()
                if(request!=spectrumRequest){
                    spectrumRequest=request
                    spectrumReady=NativeMixerTransport.setSpectrum(false)&&
                        (!request.active||NativeMixerTransport.setSpectrum(true))
                }
                val n=NativeMixerTransport.read(pcm)
                if(n>0){
                    val g=NativeMixerTransport.generation()
                    if(g!=generation){
                        val (offer,length,lead)=prepared?:return -1
                        if(!clock.begin(g,offer.uid,length,NativeMixerTransport.transitionFrame()-nativeOrigin,lead))return -1
                        if(rangeUri!=null){
                            val candidate=rangeCandidate?:return -1
                            if(candidate.offer!=offer)return -1
                            val retired=owners?.promote(candidate.owner)?:return -1
                            rangeCandidate=null
                            // Release the previous HTTP session only after the
                            // Rust mixer commits its next generation.
                            retire(retired)
                            PreloadStatus.publish(PreloadReport("Online next decoder adopted by shared mixer."))
                        }
                        sourceDuration=length;generation=g;currentUri=offer.uri;prepared=null;attempted=null
                    }
                    if(!clock.record(n/2,NativeMixerTransport.positionMs()))return -1
                }
                val now=SystemClock.elapsedRealtime()
                if(n>0&&request.active&&spectrumReady&&now-lastSpectrumMs>=50){
                    lastSpectrumMs=now
                    if(NativeMixerTransport.readSpectrum(spectrum))SpectrumStatus.publish(request,spectrum)
                }
                return n
            }
            fun manualControl(request:ManualMailbox.Request<Uri>):PcmOutputPump.Control{
                if(!SourceCompatibility.localCandidate(request.source.scheme,request.source.authority))return PcmOutputPump.Control.NONE
                val playing=!paused()
                val packed=try{
                    context.contentResolver.openAssetFileDescriptor(request.source,"r")?.use{
                        if(it.length<=0L||it.startOffset<0L)-1L
                        else NativeMixerTransport.replaceManualLocal(generation,it.parcelFileDescriptor.fd,it.startOffset,it.length,
                            request.atMs,playing,request.fade.ms,request.fade.auto,request.fade.hold,generation!=heard.generation)
                    }?:-1L
                }catch(_:Exception){-1L}
                if(packed<=0){onManualRejected(request);return PcmOutputPump.Control.ERROR}
                val length=packed/2
                val keep=packed%2==1L
                val g=NativeMixerTransport.generation()
                val frame=NativeMixerTransport.transitionFrame()
                if(g!=generation+1||frame<nativeOrigin)return PcmOutputPump.Control.ERROR
                generation=g;sourceDuration=length;currentUri=request.source
                prepared=null;attempted=null;hushed=false
                if(!NativeMixerTransport.setHush(false))return PcmOutputPump.Control.ERROR
                if(keep){
                    if(!clock.begin(g,request.uid,length,frame-nativeOrigin,request.atMs))return PcmOutputPump.Control.ERROR
                    return PcmOutputPump.Control.NONE
                }
                // Cut/paused/rapid skip: discard old buffer and publish a new
                // clock, including when a previous handoff was rendered ahead.
                track.pause();track.flush();nativeOrigin=frame
                clock=HandoffClock(request.uid,request.atMs,length,(rate*2/1000).coerceAtLeast(2),g)
                heard=clock.heard(0);isPaused=paused();onState(isPaused,heard)
                return PcmOutputPump.Control.RESET
            }
            fun seekControl():PcmOutputPump.Control{
                if(rangeUri!=null)return PcmOutputPump.Control.NONE
                manualRequest()?.let{return manualControl(it)}
                val request=seekRequest()?:return PcmOutputPump.Control.NONE
                // Never apply a seek to an already-rendered different song.
                if(request.uid!=heard.uid||request.generation!=heard.generation||
                    generation!=heard.generation||request.source!=currentUri)return PcmOutputPump.Control.NONE
                val playing=!paused()
                val length=try{
                    context.contentResolver.openAssetFileDescriptor(currentUri,"r")?.use{
                        if(it.length<=0L||it.startOffset<0L)-1L
                        else NativeMixerTransport.replaceSeekLocal(generation,it.parcelFileDescriptor.fd,
                            it.startOffset,it.length,request.atMs,playing)
                    }?:-1L
                }catch(_:Exception){-1L}
                if(length<=0)return PcmOutputPump.Control.NONE
                // The replacement has committed. Discard old queued PCM only now.
                val nextGeneration=NativeMixerTransport.generation()
                val frame=NativeMixerTransport.transitionFrame()
                if(nextGeneration!=generation+1||frame<nativeOrigin)return PcmOutputPump.Control.ERROR
                track.pause();track.flush()
                generation=nextGeneration;nativeOrigin=frame;sourceDuration=length
                prepared=null;attempted=null;hushed=false
                if(!NativeMixerTransport.setHush(false))return PcmOutputPump.Control.ERROR
                clock=HandoffClock(request.uid,request.atMs,length,(rate*2/1000).coerceAtLeast(2),generation)
                heard=clock.heard(0);isPaused=paused()
                onState(isPaused,heard)
                return PcmOutputPump.Control.RESET
            }
            return PcmOutputPump.run(::readPcm,
                {pcm,offset,count->
                    val v=volume().coerceIn(0f,1f)
                    if(v!=lastVolume){track.setVolume(v);lastVolume=v}
                    track.write(pcm,offset,count,AudioTrack.WRITE_NON_BLOCKING)
                },
                {sampleRoute();track.playbackHeadPosition.toLong()},SystemClock::elapsedRealtime,{Thread.sleep(5)},cancelled,
                paused=paused,onPause={p->
                    if(p){if(track.playState==AudioTrack.PLAYSTATE_PLAYING)track.pause()}
                    else track.play()
                    isPaused=p;onState(p,heard)
                },onPlayed={frames->
                    heard=clock.heard(frames)
                    onState(isPaused,heard)
                },fadeFrames=(rate*260/1000).coerceAtLeast(1),hardPause=hardPause,onHush={on->
                    // PC cancels any queued-but-unstarted track on pause.
                    if(on&&rangeUri!=null){
                        if(!clearRangeNext())return@run false
                    }else if(on&&prepared!=null){
                        if(!NativeMixerTransport.clearNext(generation))return@run false
                        prepared=null
                    }
                    attempted=null
                    hushed=on
                    NativeMixerTransport.setHush(on)
                },control=::seekControl,deviceLost={it==AudioTrack.ERROR_DEAD_OBJECT})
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
            if(nativeOpen){runCatching{NativeMixerTransport.close()};SpectrumStatus.clear()}
            // Stop the request's two owners before releasing the lease.
            // A late preparation must discard its own native stage.
            rangeCandidate?.let{candidate->
                candidate.discarded=true
                val h=candidate.handle
                if(h>0)runCatching{NativeMixerTransport.discardNextRangeFlac(h)}
            }
            owners?.close()
            if(owners!=null)PreloadStatus.publish(PreloadReport("Online next-track preparation stopped."))
            prepareWorker?.shutdown()
            cleanupWorker?.shutdown()
            AudioTrackStatus.publish(AudioTrackStats());AudioOutputStatus.sinkInput(null)
            NativeOutputLease.release()
        }
    }

    private fun startOnline(uri:URI,format:DirectAudioSource.Format,owner:RangeCancellation,atMs:Long):Long {
        return when(format){
            DirectAudioSource.Format.FLAC,DirectAudioSource.Format.OPUS->{
                val stream=HttpRangeSession.open(uri,cancellation=owner)?:return -1
                if(!owner.active())return -1
                if(format==DirectAudioSource.Format.FLAC)NativeMixerTransport.startRangeFlac(stream.handle,atMs)
                else NativeMixerTransport.startOnline(stream.handle,format.nativeId,DoubleArray(0),0,atMs)
            }
            DirectAudioSource.Format.DASH,DirectAudioSource.Format.HLS->{
                val plan=HttpSegmentSession.resolve(uri,format,owner)?:return -1
                if(format==DirectAudioSource.Format.DASH&&plan.urls.size==1){
                    val stream=HttpRangeSession.open(plan.urls.single(),cancellation=owner)?:return -1
                    return if(owner.active())NativeMixerTransport.startRangeFlac(stream.handle,atMs) else -1
                }
                val stream=HttpSegmentSession.open(plan,format,owner)?:return -1
                if(!owner.active())return -1
                NativeMixerTransport.startOnline(stream.handle,format.nativeId,plan.starts,plan.durationMs,atMs)
            }
        }
    }
}
