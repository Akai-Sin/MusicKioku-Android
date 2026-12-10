package io.github.akaisin.musickioku

import android.content.Context
import android.net.Uri
import android.content.SharedPreferences

/** Internal controller for the future MediaSession adapter. Only one worker
 * owns the native session and AudioTrack. The caller must hold media focus and
 * stop Media3 before using this controller. No playback is started on creation.
 *
 * Seek replaces a local decoder on the same mixer and sink when ready. The clock follows rendered Tempo timestamps and played frames.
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
    private var closing=false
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
    fun play(uri:Uri,rate:Int,atMs:Long=0,initiallyPaused:Boolean=false,trackUid:Long=0):Boolean{
        seeks.clear();manuals.clear();rejectedManual=null;lastRoute=null;lastFailure=null;immediatePause=initiallyPaused;return commands.play(uri,rate,atMs,initiallyPaused,trackUid)
    }
    fun pause(immediate:Boolean=false):Boolean{
        // Do not downgrade a safety pause with a later ordinary Pause.
        if(immediate||!commands.isPaused(commands.snapshot.id))immediatePause=immediate
        return commands.pause(true)
    }
    fun resume():Boolean{val ok=commands.pause(false);immediatePause=false;return ok}
    fun manualLocal(uri:Uri,uid:Long,atMs:Long,fade:ManualFade):Boolean{
        if(rawDeviceId!=null)return false
        val s=commands.snapshot
        if(atMs<0||s.state !in setOf(PlaybackCommands.State.PLAYING,PlaybackCommands.State.PAUSED)||
            !SourceCompatibility.localCandidate(uri.scheme,uri.authority))return false
        seeks.clear();manuals.offer(ManualMailbox.Request(s.id,uid,uri,atMs,fade));return true
    }
    fun seekLocal(uri:Uri,uid:Long,atMs:Long):Boolean{
        if(rawDeviceId!=null)return false
        val s=commands.snapshot
        if(s.trackUid!=uid||atMs<0||s.durationMs<=0||atMs>=s.durationMs||
            s.state !in setOf(PlaybackCommands.State.PLAYING,PlaybackCommands.State.PAUSED))return false
        manuals.clear();seeks.offer(SeekMailbox.Request(s.id,uid,s.generation,uri,atMs));return true
    }
    fun stop(){seeks.clear();manuals.clear();commands.stop()}
    override fun close(){
        if(closing)return
        closing=true
        eqStore.prefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
        dspStore.prefs.unregisterOnSharedPreferenceChangeListener(settingsListener)
        seeks.clear();manuals.clear();commands.close()
    }
    private fun runWorker(){
        var previous=0L
        try{
            while(true){
                val r=commands.awaitNext(previous)?:return
                previous=r.id
                val result=if(rawDeviceId!=null){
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
        }finally{commands.close()}
    }
}
