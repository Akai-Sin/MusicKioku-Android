package io.github.akaisin.musickioku

import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.common.audio.AudioProcessor
import android.content.Context
import android.content.SharedPreferences
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collect

@androidx.media3.common.util.UnstableApi
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private lateinit var stateStore: PlaybackStateStore
    private lateinit var equalizer: SessionEqualizer
    private lateinit var dsp: MusicDspProcessor
    private lateinit var analysisTap: MixAnalysisTap
    private val primaryBass = BassSwapProcessor()
    private lateinit var outputMonitor: AudioOutputMonitor
    private lateinit var usbMixer: UsbMixerPreference
    private val outputScope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var crossfade: LocalCrossfade? = null
    private val preloadMemory=PreloadMemory()
    private lateinit var preloadFactory:PreloadSourceFactory
    private var preloader:NextTrackPreloader?=null
    private lateinit var modeSettings: OutputModeSettings
    private var activeMode=OutputMode.DSP
    private var activeBuffer=BufferProfile.BALANCED
    private var trackTelemetry:AudioTrackTelemetry?=null
    private var switching=false
    private var failedRequest:PlaybackOutputConfig?=null
    private val modeListener=SharedPreferences.OnSharedPreferenceChangeListener { _,_ ->
        failedRequest=null
        handler.post { applyRequestedMode() }
    }
    private val handler = Handler(Looper.getMainLooper())
    private var lastState: ResumeState? = null
    private val checkpoint = object : Runnable {
        override fun run() {
            session?.player?.let { player ->
                save(player)
                (player as? ExoPlayer)?.let { equalizer.refresh(it.audioSessionId) }
                outputMonitor.refresh()
                usbMixer.reconcile()
                applyRequestedMode()
            }
            handler.postDelayed(this, 5000L)
        }
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if(switching || session?.player!==player)return
            if(activeMode==OutputMode.HI_RES && player.playbackParameters!=PlaybackParameters.DEFAULT){
                player.playbackParameters=PlaybackParameters.DEFAULT
            }
            if(events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED))handler.post { applyRequestedMode() }
            if(events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) || events.contains(Player.EVENT_POSITION_DISCONTINUITY)) analysisTap.invalidate()
            if (events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                events.contains(Player.EVENT_POSITION_DISCONTINUITY) ||
                events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) ||
                events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED) ||
                events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED) ||
                events.contains(Player.EVENT_REPEAT_MODE_CHANGED)) save(player)
        }
    }

    private fun createPlayer(mode:OutputMode,buffer:BufferProfile):ExoPlayer {
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean): AudioSink {
                val builder=DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(mode.floatPreferred)
                    .setEnableAudioTrackPlaybackParams(false)
                if(mode.usesEffects)builder.setAudioProcessors(arrayOf<AudioProcessor>(dsp,primaryBass))
                return ReportingAudioSink(builder.build(),if(mode==OutputMode.HI_RES)usbMixer else null)
            }
        }
        val loadControl=DefaultLoadControl.Builder()
            .setBufferDurationsMs(buffer.minMs,buffer.maxMs,buffer.startMs,buffer.rebufferMs)
            .setTargetBufferBytes(buffer.targetBytes)
            .setPrioritizeTimeOverSizeThresholds(false).build()
        return ExoPlayer.Builder(this, renderers).setLoadControl(loadControl)
            .setMediaSourceFactory(DefaultMediaSourceFactory(preloadFactory)).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            setHandleAudioBecomingNoisy(true)
        }
    }

    private val audioSessionListener=object:Player.Listener{
        override fun onAudioSessionIdChanged(audioSessionId:Int){equalizer.refresh(audioSessionId)}
    }
    private fun detachTelemetry(player:ExoPlayer){
        trackTelemetry?.let{player.removeAnalyticsListener(it);it.close()}
        trackTelemetry=null
    }
    private fun attach(player:ExoPlayer){
        trackTelemetry=AudioTrackTelemetry().also{player.addAnalyticsListener(it)}
        preloader=NextTrackPreloader(this,player,activeBuffer,preloadMemory)
        equalizer.setBypass(!activeMode.usesEffects)
        player.addListener(listener)
        player.addListener(audioSessionListener)
        equalizer.refresh(player.audioSessionId)
        if(activeMode.usesEffects) crossfade=LocalCrossfade(this,player,analysisTap,primaryBass,preloadFactory)
        else {
            DspStatus.publish("Bypassed in Hi-Res mode.")
            CrossfadeStatus.publish("Bypassed in Hi-Res mode.")
            analysisTap.invalidate()
        }
    }
    private fun modeMessage()=if(activeMode==OutputMode.HI_RES)
        "Hi-Res preferred: float PCM where supported; app DSP, EQ and crossfade bypassed."
        else "Standard DSP playback."
    private fun applyRequestedMode(){
        val current=session ?: return
        if(switching)return
        val old=current.player as? ExoPlayer ?: return
        val requested=modeSettings.load()
        val requestedBuffer=modeSettings.buffer()
        val config=PlaybackOutputConfig(requested,requestedBuffer)
        if(requested==activeMode && requestedBuffer==activeBuffer){
            OutputModeStatus.publish(OutputModeState(requested,activeMode,modeMessage(),requestedBuffer,activeBuffer));return
        }
        if(failedRequest==config)return
        if(old.playWhenReady){
            OutputModeStatus.publish(OutputModeState(requested,activeMode,"Pause playback to apply output or buffer changes.",requestedBuffer,activeBuffer));return
        }
        switching=true
        var replacement:ExoPlayer?=null
        try{
            val items=(0 until old.mediaItemCount).map{old.getMediaItemAt(it)}
            val index=old.currentMediaItemIndex
            val position=old.currentPosition.coerceAtLeast(0L)
            val parameters=requested.playback(old.playbackParameters.speed,old.playbackParameters.pitch)
            val next=createPlayer(requested,requestedBuffer)
            replacement=next
            if(index in items.indices)next.setMediaItems(items,index,position)
            next.repeatMode=old.repeatMode
            next.shuffleModeEnabled=old.shuffleModeEnabled
            next.playbackParameters=PlaybackParameters(parameters.first,parameters.second)
            // Never raise user volume or auto-start a stream when changing mode.
            crossfade?.close();crossfade=null
            preloader?.close();preloader=null
            next.volume=old.volume
            next.playWhenReady=false
            old.removeListener(listener);old.removeListener(audioSessionListener)
            detachTelemetry(old)
            equalizer.setBypass(true)
            try{current.setPlayer(next)}catch(e:Exception){
                attach(old);throw e
            }
            replacement=null
            activeMode=requested
            activeBuffer=requestedBuffer
            runCatching{old.release()}
            if(activeMode!=OutputMode.HI_RES){UsbMixerStatus.select(null);usbMixer.clear()}
            AudioOutputStatus.sinkInput(null)
            attach(next)
            save(next)
            OutputModeStatus.publish(OutputModeState(requested,activeMode,modeMessage()+" Press Play to resume.",requestedBuffer,activeBuffer))
        }catch(_:Exception){
            replacement?.let{runCatching{it.release()}}
            failedRequest=config
            OutputModeStatus.publish(OutputModeState(requested,activeMode,"Output change failed; current configuration retained where possible. Change selection to retry.",requestedBuffer,activeBuffer))
        }finally{switching=false}
    }

    override fun onCreate() {
        super.onCreate()
        stateStore = PlaybackStateStore(this)
        preloadFactory=PreloadSourceFactory(this,preloadMemory)
        outputMonitor = AudioOutputMonitor(this)
        UsbMixerStatus.select(null)
        usbMixer=UsbMixerPreference(this)
        outputScope.launch{UsbMixerStatus.request.collect{usbMixer.reconcile()}}
        modeSettings = OutputModeSettings(this)
        activeMode=modeSettings.load()
        activeBuffer=modeSettings.buffer()
        equalizer = SessionEqualizer(this)
        analysisTap = MixAnalysisTap(this)
        dsp = MusicDspProcessor(this,analysisTap)
        val player = createPlayer(activeMode,activeBuffer)
        // Restore only items still present in the user-owned library. Do not auto-play
        // or open a network stream just because the service was recreated.
        val library = Library(this).load().associateBy { it.uri }
        stateStore.load()?.let { old ->
            ResumeQueue.restore(old, library.keys)?.let { restored ->
                val items = restored.ids.mapNotNull { library[it]?.item() }
                if (items.isNotEmpty()) {
                    player.setMediaItems(items, restored.index, restored.positionMs)
                    val params=activeMode.playback(restored.speed,restored.pitch)
                    player.playbackParameters = PlaybackParameters(params.first,params.second)
                    player.shuffleModeEnabled = restored.shuffle
                    player.repeatMode = restored.repeat
                    player.playWhenReady = false
                }
            }
        }
        val intent = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, player).setSessionActivity(intent).build()
        attach(player)
        modeSettings.prefs.registerOnSharedPreferenceChangeListener(modeListener)
        OutputModeStatus.publish(OutputModeState(activeMode,activeMode,modeMessage(),activeBuffer,activeBuffer))
        handler.postDelayed(checkpoint, 5000L)
    }

    private fun save(player: Player) {
        val count = player.mediaItemCount
        val index = player.currentMediaItemIndex
        val next = if (index in 0 until count) {
            val start = (index - ResumeQueue.LIMIT / 4).coerceAtLeast(0)
                .coerceAtMost((count - ResumeQueue.LIMIT).coerceAtLeast(0))
            val ids = (start until minOf(start + ResumeQueue.LIMIT, count))
                .map { player.getMediaItemAt(it).mediaId }
            ResumeQueue.capture(ids, index - start, player.currentPosition,
                player.playbackParameters.speed, player.playbackParameters.pitch,
                player.shuffleModeEnabled, player.repeatMode)
        } else null
        if (next != lastState) {
            stateStore.save(next)
            lastState = next
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        modeSettings.prefs.unregisterOnSharedPreferenceChangeListener(modeListener)
        crossfade?.close()
        crossfade = null
        preloader?.close();preloader=null
        equalizer.close()
        session?.let {
            val player=it.player
            player.removeListener(listener)
            player.removeListener(audioSessionListener)
            (player as? ExoPlayer)?.let{detachTelemetry(it)}
            save(player)
            it.release()
            player.release()
            dsp.close()
            analysisTap.close()
        }
        outputScope.cancel()
        usbMixer.close()
        outputMonitor.close()
        OutputModeStatus.publish(OutputModeState(requested=modeSettings.load(),requestedBuffer=modeSettings.buffer()))
        session = null
        super.onDestroy()
    }
}
