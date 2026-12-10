package io.github.akaisin.musickioku

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.net.Uri
import kotlinx.coroutines.*
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.common.audio.AudioProcessor
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class CrossfadeSettings(context: Context) {
    private val prefs=context.applicationContext.getSharedPreferences("crossfade",Context.MODE_PRIVATE)
    fun load()=CrossfadeConfig(prefs.getBoolean("enabled",false),prefs.getInt("seconds",6).coerceIn(1,12),prefs.getBoolean("automix",false),prefs.getBoolean("bass_swap",false))
    fun save(config: CrossfadeConfig) {
        prefs.edit().putBoolean("enabled",config.enabled).putInt("seconds",config.seconds.coerceIn(1,12)).putBoolean("automix",config.automix).remove("intro_skip").putBoolean("bass_swap",config.bassSwap).remove("beat_align").apply()
    }
}
object CrossfadeStatus {
    private val mutable=MutableStateFlow("Disabled.")
    val state=mutable.asStateFlow()
    internal fun publish(text:String){mutable.value=text}
}

/** Experimental local-file overlap. The primary player remains the MediaSession owner.
 * All player operations run on the service's main looper. No stream URLs are resolved. */
@UnstableApi
class LocalCrossfade(private val context:Context, private val primary:ExoPlayer, private val primaryBass:BassSwapProcessor, private val preloadFactory:PreloadSourceFactory) {
    private val handler=Handler(Looper.getMainLooper())
    private val settings=CrossfadeSettings(context)
    private val eq=EqSettings(context)
    private val dsp=DspSettings(context)
    private var shadow:ExoPlayer?=null
    private var shadowBass:BassSwapProcessor?=null
    private var bassActive=false
    private var sourceIndex=-1
    private var targetIndex=-1
    private var sourceId=""
    private var targetId=""
    private var baseVolume=1f
    private var lastVolume:Float?=null
    private var startRemaining=0L
    private var handoff=false
    private var handoffAt=0L
    private var targetPosition=0L
    private var attempted=false
    private var attemptedIndex=-1
    private var attemptedId=""
    private var closed=false
    private var activeConfig:CrossfadeConfig?=null
    private var plannedMs=0L
    private var mixLabel=""
    private val probeScope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private data class ProbeKey(val sourceIndex:Int,val sourceId:String,val nextIndex:Int,val uri:Uri,val sourceUri:Uri,val duration:Long,val auto:Boolean,val base:Int)
    private var probeKey:ProbeKey?=null
    private var probeJob:Job?=null
    private var introMs=0L
    private var tailCue:DesktopTailCue?=null
    private var handoffCorrected=false
    private var appliedIntroMs=0L
    private val tick=object:Runnable {
        override fun run(){
            if(closed)return
            try { step() } catch(_:Exception) { cancel("Crossfade unavailable; normal playback.") }
            if(!closed)handler.postDelayed(this,if(shadow!=null)50L else 350L)
        }
    }
    private val listener=object:Player.Listener {
        override fun onEvents(player:Player, events:Player.Events) {
            if(events.contains(Player.EVENT_TIMELINE_CHANGED) || events.contains(Player.EVENT_POSITION_DISCONTINUITY) ||
                events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) || !player.playWhenReady) clearProbe()
            if(shadow==null)return
            if(!player.playWhenReady || player.playbackSuppressionReason!=Player.PLAYBACK_SUPPRESSION_REASON_NONE ||
                events.contains(Player.EVENT_PLAYER_ERROR) || events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED) || events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED) ||
                events.contains(Player.EVENT_REPEAT_MODE_CHANGED)) {
                cancel("Crossfade cancelled; normal playback.")
            } else if(events.contains(Player.EVENT_POSITION_DISCONTINUITY) &&
                (!handoff || player.currentMediaItemIndex!=targetIndex ||
                    kotlin.math.abs(player.currentPosition-targetPosition)>1000L)) {
                cancel("Position changed; normal playback.")
            } else if(!handoff && events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                cancel("Track changed; normal playback.")
            }
        }
    }
    init { primary.addListener(listener);handler.post(tick) }

    private fun local(index:Int):Boolean =
        index in 0 until primary.mediaItemCount &&
            primary.getMediaItemAt(index).localConfiguration?.uri?.scheme=="content"

    private fun supported():Boolean {
        val e=eq.load()
        return (!e.enabled || e.gains.all{it==0f}) && dsp.load().bypass &&
            primary.playbackParameters.speed==1f && primary.playbackParameters.pitch==1f &&
            !primary.shuffleModeEnabled && primary.repeatMode==Player.REPEAT_MODE_OFF
    }

    private fun clearProbe(){
        probeKey=null;introMs=0L;tailCue=null;probeJob?.cancel()
    }
    private fun makeProbeKey(cfg:CrossfadeConfig,index:Int,id:String,next:Int,duration:Long):ProbeKey? {
        if(!local(index)||!local(next))return null
        val uri=primary.getMediaItemAt(next).localConfiguration?.uri ?: return null
        val source=primary.getMediaItemAt(index).localConfiguration?.uri ?: return null
        return ProbeKey(index,id,next,uri,source,duration,cfg.automix,cfg.durationMs.toInt())
    }
    private fun prepareCues(cfg:CrossfadeConfig,index:Int,id:String,next:Int,remaining:Long,duration:Long){
        if(remaining !in 1L..45000L){clearProbe();return}
        val key=makeProbeKey(cfg,index,id,next,duration)?:run{clearProbe();return}
        if(probeKey==key)return
        if(probeJob?.isCompleted==false){clearProbe();return}
        probeKey=key;introMs=0L;tailCue=null
        probeJob=probeScope.launch {
            val (tail,lead)=withContext(Dispatchers.IO){
                suspend fun <T> safe(block:suspend()->T):T?=try{block()}catch(e:CancellationException){throw e}catch(_:Exception){null}
                val tail=if(key.auto)safe{DesktopCueProbe.tail(context,key.sourceUri,key.duration,key.base)}else null
                val lead=safe{DesktopCueProbe.intro(context,key.uri,key.auto)}?:0L
                tail to lead
            }
            if(probeKey==key){tailCue=tail;introMs=lead}
        }
    }

    private fun step(){
        val cfg=settings.load()
        if(!cfg.enabled){clearProbe();cancel("Disabled.");return}
        if(!supported()){clearProbe();cancel("Bypassed while EQ, DSP, speed/pitch, shuffle or repeat is active.");return}
        if(activeConfig!=null && activeConfig!=cfg){cancel("Settings changed; normal playback.");return}
        if(!primary.playWhenReady || primary.playbackSuppressionReason!=Player.PLAYBACK_SUPPRESSION_REASON_NONE){
            clearProbe();cancel("Waiting for playback.");return
        }
        val secondary=shadow
        if(secondary!=null && lastVolume!=null && kotlin.math.abs(primary.volume-lastVolume!!)>0.001f){
            cancel("Volume changed; normal playback.");return
        }
        if(handoff && secondary!=null) {
            if(primary.currentMediaItemIndex!=targetIndex || primary.currentMediaItem?.mediaId!=targetId ||
                SystemClock.elapsedRealtime()-handoffAt>1500L ||
                !secondary.playWhenReady || secondary.playbackState==Player.STATE_ENDED || secondary.playerError!=null){
                cancel("Handoff interrupted; normal playback.");return
            }
            if(primary.isPlaying){
                val drift=secondary.currentPosition-primary.currentPosition
                if(!handoffCorrected && kotlin.math.abs(drift) in 120L..700L &&
                    SystemClock.elapsedRealtime()-handoffAt<650L){
                    handoffCorrected=true
                    targetPosition=secondary.currentPosition
                    primary.seekTo(targetIndex,targetPosition)
                }else cancel("Transition complete.")
            }
            return
        }
        if(!primary.isPlaying){cancel("Waiting for playback.");return}
        val index=primary.currentMediaItemIndex
        val id=primary.currentMediaItem?.mediaId.orEmpty()
        val next=primary.nextMediaItemIndex
        val duration=primary.duration
        val remaining=duration-primary.currentPosition
        if(index!=attemptedIndex || id!=attemptedId){attempted=false;attemptedIndex=index;attemptedId=id}
        if(secondary==null){
            if(attempted)return
            if(duration!=C.TIME_UNSET)prepareCues(cfg,index,id,next,remaining,duration)
            // Plan once near the track end, not on every player poll.
            val maxFade=if(cfg.automix)maxOf(9500L,cfg.durationMs) else cfg.durationMs
            if(!local(index)||!local(next)||duration==C.TIME_UNSET||
                !CrossfadeMath.eligible(remaining,duration,maxFade)){
                CrossfadeStatus.publish("Ready — local consecutive tracks only.");return
            }
            // Let an in-flight intro probe finish before allocating the shadow decoder.
            // Do not cancel/restart the same probe on each tick.
            if(probeJob?.isCompleted==false && remaining>maxOf(500L,cfg.durationMs))return
            if(probeJob?.isCompleted==false)clearProbe()
            val key=makeProbeKey(cfg,index,id,next,duration)
            val stats=tailCue.takeIf{cfg.automix&&key!=null&&probeKey==key}
            plannedMs=stats?.transitionMs?:cfg.durationMs
            if(!CrossfadeMath.eligible(remaining,duration,plannedMs))return
            attempted=true
            mixLabel=if(cfg.automix) "AutoMix: ${stats?.bpm?.let{"${it.toInt()} BPM"} ?: "BPM unknown"}, ${plannedMs/1000f}s" else "Crossfade: ${plannedMs/1000f}s"
            sourceIndex=index;sourceId=id;targetIndex=next
            val item=primary.getMediaItemAt(next)
            targetId=item.mediaId
            appliedIntroMs=if(key!=null && probeKey==key)introMs else 0L
            clearProbe() // the probe worker has already completed
            if(appliedIntroMs>0L)mixLabel+=" · intro skip ${appliedIntroMs} ms"
            activeConfig=cfg
            baseVolume=primary.volume
            val bass=BassSwapProcessor()
            shadowBass=bass
            bass.setBassGain(if(cfg.automix&&cfg.bassSwap)0f else 1f)
            val renderers=object:DefaultRenderersFactory(context){
                override fun buildAudioSink(context:Context,enableFloatOutput:Boolean,enableAudioTrackPlaybackParams:Boolean):AudioSink =
                    DefaultAudioSink.Builder(context).setEnableFloatOutput(false)
                        .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                        .setAudioProcessors(arrayOf<AudioProcessor>(bass)).build()
            }
            val s=ExoPlayer.Builder(context,renderers)
                .setMediaSourceFactory(DefaultMediaSourceFactory(preloadFactory)).build()
            shadow=s
            s.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),false)
            s.setHandleAudioBecomingNoisy(true)
            s.volume=0f
            s.setMediaItem(item,appliedIntroMs)
            s.prepare()
            CrossfadeStatus.publish("$mixLabel — preparing next local track.")
            return
        }
        if(index!=sourceIndex || id!=sourceId || next!=targetIndex || !local(next) ||
            primary.getMediaItemAt(next).mediaId!=targetId || remaining<=0 || secondary.playerError!=null ||
            secondary.playbackState==Player.STATE_ENDED){
            cancel("Next track changed or unavailable; normal playback.");return
        }
        if(secondary.playbackState!=Player.STATE_READY){
            if(startRemaining>0L || remaining<350L)cancel("Next track not ready; normal playback.")
            return
        }
        if(startRemaining==0L) {
            if(remaining>plannedMs)return
            // A short track or late preparation must not start an unstable overlap.
            if(remaining<500L || secondary.duration==C.TIME_UNSET || secondary.duration-appliedIntroMs<remaining+2000L){
                cancel("Track too short or not ready; normal playback.");return
            }
            startRemaining=remaining
            bassActive=cfg.automix&&cfg.bassSwap&&primaryBass.supported&&shadowBass?.supported==true
            if(!bassActive){primaryBass.setBassGain(1f);shadowBass?.setBassGain(1f)}
            secondary.play()
            CrossfadeStatus.publish("$mixLabel — overlapping local tracks." + if(bassActive)" · 140 Hz bass swap" else if(cfg.automix&&cfg.bassSwap)" · bass bypass" else "")
        }
        if((!secondary.playWhenReady || !secondary.isPlaying) && startRemaining-remaining>300L){
            cancel("Second stream interrupted; normal playback.");return
        }
        val progress=CrossfadeMath.progress(startRemaining,remaining)
        if(bassActive && (!primaryBass.supported || shadowBass?.supported!=true)){
            bassActive=false
            primaryBass.setBassGain(1f);shadowBass?.setBassGain(1f)
            CrossfadeStatus.publish("$mixLabel — bass bypassed; normal overlap.")
        }
        if(bassActive){
            val bands=BassSwapMath.relativeGains(progress)
            primaryBass.setBassGain(bands.outgoing)
            shadowBass?.setBassGain(bands.incoming)
        }
        val weights=CrossfadeMath.weights(progress)
        primary.volume=baseVolume*weights.outgoing;lastVolume=primary.volume
        secondary.volume=baseVolume*weights.incoming
        if(remaining<=120L && secondary.isPlaying){
            // Keep secondary audible until primary seeks and becomes ready.
            handoff=true;handoffCorrected=false;handoffAt=SystemClock.elapsedRealtime()
            targetPosition=secondary.currentPosition
            primary.volume=0f;lastVolume=0f
            primaryBass.setBassGain(1f);shadowBass?.setBassGain(1f)
            secondary.volume=baseVolume
            primary.seekTo(targetIndex,targetPosition)
        }
    }

    private fun cancel(message:String){
        val previous=shadow
        shadow=null
        primaryBass.setBassGain(1f);shadowBass?.setBassGain(1f);shadowBass=null;bassActive=false
        if(previous!=null){
            // Silence the shadow before restoring primary gain; no double full-volume frame.
            runCatching{previous.volume=0f;previous.pause()}
            lastVolume?.let{if(kotlin.math.abs(primary.volume-it)<=0.001f)primary.volume=baseVolume}
            runCatching{previous.release()}
        }
        lastVolume=null;startRemaining=0L;handoff=false;activeConfig=null;plannedMs=0L;mixLabel="";appliedIntroMs=0L;handoffCorrected=false
        CrossfadeStatus.publish(message)
    }
    fun close(){
        closed=true;clearProbe();probeScope.cancel();handler.removeCallbacks(tick);primary.removeListener(listener);cancel("Disabled.")
    }
}
