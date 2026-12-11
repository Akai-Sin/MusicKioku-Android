package io.github.akaisin.musickioku

import android.content.Context
import android.net.Uri
import android.content.SharedPreferences
import java.net.URI
import java.util.concurrent.Executors

/** Internal controller for the future MediaSession adapter. Only one worker
 * owns the native session and AudioTrack. The caller must hold media focus and
 * stop Media3 before using this controller. No playback is started on creation.
 *
 * Local seek replaces a decoder on the same mixer. Direct HTTPS FLAC seek
 * cancels the previous range session and opens the replacement on this same
 * output worker. Clock reports are gated by the current request ID.
 */
internal class DesktopPlaybackController(context:Context,private val rawDeviceId:Int?=null):AutoCloseable {
    private val app=context.applicationContext
    private val commands=PlaybackCommands<Uri>()
    private val seeks=SeekMailbox<Uri>()
    private val manuals=ManualMailbox<Uri>()
    @Volatile private var rejectedManual:ManualMailbox.Request<Uri>?=null
    @Volatile private var lastRoute:Pair<Long,Int>?=null
    @Volatile private var lastFailure:Pair<Long,PcmOutputPump.Result>?=null
    fun routeId(id:Long)=lastRoute?.takeIf{it.first==id}?.second
    fun failure(id:Long)=lastFailure?.takeIf{it.first==id}?.second
    fun releasedPause(id:Long)=rawDeviceId!=null&&commands.releasedPause(id)
    // Control commands and ownership changes share this monitor. A potentially
    // blocking HTTPS disconnect never runs on the service/main control thread.
    private var closing=false
    private var rangeId:Long?=null
    private var rangeFormat:DirectAudioSource.Format?=null
    private var activeRange:RangeCancellation?=null
    private val rangeCleanup=Executors.newSingleThreadExecutor{r->
        Thread(r,"MusicKioku-RangeCancel").apply{isDaemon=true}
    }
    private fun cancelRangeLocked(){
        val owner=activeRange?:return
        activeRange=null
        rangeCleanup.execute{owner.close()}
    }
    val outputStopped get()=!worker.isAlive
    fun rejectedSelection(id:Long)=rejectedManual?.takeIf{it.playbackId==id}
    fun cancelManual(){manuals.clear()}
    val state get()=commands.snapshot
    @Volatile private var immediatePause=false
    @Volatile private var nextOffer:NextLocalOffer?=null
    fun offerNext(offer:NextLocalOffer?){nextOffer=offer}
    @Volatile private var volume=1f
    @Volatile private var tempo=RustTempoRequest()
    private val eqStore=EqSettings(app)
    private val dspStore=DspSettings(app)
    @Volatile private var effects=RustEffects(eqStore.load(),dspStore.load())
    private val settingsListener=SharedPreferences.OnSharedPreferenceChangeListener{_,_->
        effects=RustEffects(eqStore.load(),dspStore.load())
    }
    init{eqStore.prefs.registerOnSharedPreferenceChangeListener(settingsListener);dspStore.prefs.registerOnSharedPreferenceChangeListener(settingsListener)}
    fun setTempo(request:RustTempoRequest){tempo=request}
    fun setVolume(v:Float){if(v.isFinite())volume=v.coerceIn(0f,1f)}
    private val worker=Thread({runWorker()},"MusicKioku-RustPlayback").apply{isDaemon=true;start()}
    @Synchronized
    fun play(uri:Uri,rate:Int,atMs:Long=0,initiallyPaused:Boolean=false,trackUid:Long=0):Boolean{
        return start(uri,rate,atMs,initiallyPaused,trackUid,null)
    }
    /** Internal explicit entry point for an authorized HTTPS audio URL.
     * Provider eligibility and audio focus are the caller's responsibility.
     */
    @Synchronized
    fun playRange(uri:Uri,format:DirectAudioSource.Format,rate:Int,atMs:Long=0,initiallyPaused:Boolean=false,trackUid:Long=0):Boolean{
        if(rawDeviceId!=null||rangeUri(uri)==null||atMs !in 0L until 43_200_000L)return false
        return start(uri,rate,atMs,initiallyPaused,trackUid,format)
    }
    private fun rangeUri(uri:Uri):URI?=runCatching{URI(uri.toString())}.getOrNull()
        ?.takeIf{it.scheme=="https"&&it.host!=null&&it.userInfo==null&&it.fragment==null}
    private fun start(uri:Uri,rate:Int,atMs:Long,initiallyPaused:Boolean,trackUid:Long,format:DirectAudioSource.Format?):Boolean{
        if(closing||rate !in 8000..192000||atMs<0)return false
        seeks.clear();manuals.clear();rejectedManual=null;lastRoute=null;lastFailure=null
        immediatePause=initiallyPaused;nextOffer=null
        if(!commands.play(uri,rate,atMs,initiallyPaused,trackUid))return false
        rangeId=if(format!=null)commands.snapshot.id else null
        rangeFormat=format
        cancelRangeLocked()
        return true
    }
    /** Latest-wins replacement, preserves play/pause intent. A late callback
     * from the old decoder is rejected by PlaybackCommands.report.
     */
    @Synchronized
    fun seekRange(uid:Long,atMs:Long):Boolean{
        val s=commands.snapshot
        if(closing||rangeId!=s.id||s.trackUid!=uid||atMs !in 0L until 43_200_000L||
            s.state !in setOf(PlaybackCommands.State.PREPARING,PlaybackCommands.State.PLAYING,PlaybackCommands.State.PAUSED))return false
        if(!commands.seek(atMs))return false
        nextOffer=null
        rangeId=commands.snapshot.id
        lastRoute=null;lastFailure=null
        cancelRangeLocked()
        return true
    }
    @Synchronized
    fun pause(immediate:Boolean=false):Boolean{
        // Do not downgrade a safety pause with a later ordinary Pause.
        if(immediate||!commands.isPaused(commands.snapshot.id))immediatePause=immediate
        return commands.pause(true)
    }
    @Synchronized
    fun resume():Boolean{val ok=commands.pause(false);immediatePause=false;return ok}
    @Synchronized
    fun manualLocal(uri:Uri,uid:Long,atMs:Long,fade:ManualFade):Boolean{
        if(rawDeviceId!=null||rangeId!=null)return false
        val s=commands.snapshot
        if(atMs<0||s.state !in setOf(PlaybackCommands.State.PLAYING,PlaybackCommands.State.PAUSED)||
            !SourceCompatibility.localCandidate(uri.scheme,uri.authority))return false
        seeks.clear();manuals.offer(ManualMailbox.Request(s.id,uid,uri,atMs,fade));return true
    }
    @Synchronized
    fun seekLocal(uri:Uri,uid:Long,atMs:Long):Boolean{
        if(rawDeviceId!=null||rangeId!=null)return false
        val s=commands.snapshot
        if(s.trackUid!=uid||atMs<0||s.durationMs<=0||atMs>=s.durationMs||
            s.state !in setOf(PlaybackCommands.State.PLAYING,PlaybackCommands.State.PAUSED))return false
        manuals.clear();seeks.offer(SeekMailbox.Request(s.id,uid,s.generation,uri,atMs));return true
    }
    @Synchronized
    fun stop(){seeks.clear();manuals.clear();commands.stop();rangeId=null;cancelRangeLocked()}
    @Synchronized
    override fun close(){
        if(closing)return
        closing=true
        eqStore.prefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
        dspStore.prefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
        seeks.clear();manuals.clear();commands.close()
        rangeId=null;cancelRangeLocked();rangeCleanup.shutdown()
    }
    private data class Selection(val owner:RangeCancellation?,val format:DirectAudioSource.Format?)
    private fun runWorker(){
        var previous=0L
        try{
            while(true){
                val r=commands.awaitNext(previous)?:return
                previous=r.id
                // Claim only a request that is still current after awaitNext.
                // The control side cannot miss a cancellation between this
                // registration and opening the HTTPS probe.
                val selection=synchronized(this){
                    if(commands.cancelled(r.id))null
                    else {
                        val owner=if(rangeId==r.id)RangeCancellation() else null
                        if(owner!=null)activeRange=owner
                        Selection(owner,if(owner!=null)rangeFormat else null)
                    }
                }?:continue
                val owner=selection.owner
                val result=if(owner!=null){
                    try{
                        val url=rangeUri(r.source)
                        val format=selection.format
                        if(url==null||format==null)PcmOutputPump.Result.SOURCE_ERROR
                        else DesktopAudioTrackOutput.playOnline(app,url,format,r.rate,r.atMs,owner,
                            paused={commands.isPaused(r.id)},hardPause={immediatePause},volume={volume},
                            tempo={tempo},effects={effects},trackUid=r.trackUid,
                            nextOffer={nextOffer?.takeIf{it.requestId==r.id}},
                            onRoute={lastRoute=r.id to it},
                            onState={paused,heard->
                                commands.report(r.id,if(paused)PlaybackCommands.State.PAUSED else PlaybackCommands.State.PLAYING,
                                    heard.positionMs,heard.durationMs,heard.uid,heard.generation)
                            })
                    }finally{
                        owner.close()
                        synchronized(this){if(activeRange===owner)activeRange=null}
                    }
                }else if(rawDeviceId!=null){
                    lastRoute=r.id to rawDeviceId
                    RawAudioTrackOutput.playLocal(app,r.source,r.atMs,rawDeviceId,
                        cancelled={commands.cancelled(r.id)},paused={commands.isPaused(r.id)},
                        onState={paused,position,duration->
                            commands.report(r.id,if(paused)PlaybackCommands.State.PAUSED else PlaybackCommands.State.PLAYING,
                                position,duration,r.trackUid,1L)
                        })
                }else DesktopAudioTrackOutput.playLocal(app,r.source,r.rate,r.atMs,
                    cancelled={commands.cancelled(r.id)},paused={commands.isPaused(r.id)},hardPause={immediatePause},volume={volume},
                    tempo={tempo},effects={effects},trackUid=r.trackUid,
                    nextOffer={nextOffer?.takeIf{it.requestId==r.id}},
                    seekRequest={seeks.take(r.id)},manualRequest={manuals.take(r.id)},
                    onManualRejected={rejectedManual=it},onRoute={lastRoute=r.id to it},
                    onState={paused,heard->
                        commands.report(r.id,if(paused)PlaybackCommands.State.PAUSED else PlaybackCommands.State.PLAYING,heard.positionMs,heard.durationMs,heard.uid,heard.generation)
                    })
                if(result!=PcmOutputPump.Result.COMPLETE&&result!=PcmOutputPump.Result.CANCELLED&&
                    result!=PcmOutputPump.Result.PAUSED_RELEASED)lastFailure=r.id to result
                commands.finish(r.id,when(result){
                    PcmOutputPump.Result.COMPLETE->PlaybackCommands.State.ENDED
                    PcmOutputPump.Result.CANCELLED->PlaybackCommands.State.IDLE
                    PcmOutputPump.Result.PAUSED_RELEASED->PlaybackCommands.State.PAUSED
                    else->PlaybackCommands.State.ERROR
                })
            }
        }catch(_:InterruptedException){
            Thread.currentThread().interrupt()
        }finally{
            synchronized(this){
                commands.close();rangeId=null;cancelRangeLocked();rangeCleanup.shutdown()
            }
        }
    }
}
