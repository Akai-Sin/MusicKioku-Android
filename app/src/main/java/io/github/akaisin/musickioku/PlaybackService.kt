package io.github.akaisin.musickioku

import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Build
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.MediaItem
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collect

@androidx.media3.common.util.UnstableApi
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private lateinit var stateStore: PlaybackStateStore
    private lateinit var dsp: MusicDspProcessor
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
    private var destroying=false
    private var probeJob:Job?=null
    private var routeRevision=0L
    private data class StartupSelection(val player:ExoPlayer,val index:Int,val item:MediaItem?)
    private val startupWindow=NativeStartupWindow<StartupSelection>()
    private fun observeStartup(player:ExoPlayer)=startupWindow.observe(
        StartupSelection(player,player.currentMediaItemIndex,player.currentMediaItem),player.isPlaying)
    private data class RouteKey(val queue:QueueTransfer<MediaItem>,val positionKey:Long,val playing:Boolean,val revision:Long,val rawDeviceId:Int?,val rangeMode:Boolean=false){
        val items get()=queue.items
        val index get()=queue.index
    }
    private var nativeWakeLock:PowerManager.WakeLock?=null
    private val probeGate=BackendProbeGate<RouteKey>()
    private var blockedQueue:List<MediaItem>?=null
    private var frozen:DesktopSessionPlayer?=null
    private var fallbackReason=""
    private val retryFallback=Runnable{reconcileBackend()}
    private var failedRequest:PlaybackOutputConfig?=null
    private val modeListener=SharedPreferences.OnSharedPreferenceChangeListener { _,_ ->
        failedRequest=null
        handler.post { applyRequestedMode();reconcileBackend() }
    }
    private val handler = Handler(Looper.getMainLooper())
    private var lastState: ResumeState? = null
    private val checkpoint = object : Runnable {
        override fun run() {
            session?.player?.let { player ->
                save(player)
                outputMonitor.refresh()
                if((player as? DesktopSessionPlayer)?.rawDeviceId==null)usbMixer.reconcile()
                applyRequestedMode();reconcileBackend()
                syncNativeWakeLock(renew=true)
            }
            handler.postDelayed(this, 5000L)
        }
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if(switching || session?.player!==player)return
            (player as? ExoPlayer)?.let{observeStartup(it)}
            if(activeMode==OutputMode.HI_RES && player.playbackParameters!=PlaybackParameters.DEFAULT){
                player.playbackParameters=PlaybackParameters.DEFAULT
            }
            // Discontinuities and timeline edits invalidate an in-flight probe,
            // even when the same media item becomes selected again.
            if(events.contains(Player.EVENT_POSITION_DISCONTINUITY)||events.contains(Player.EVENT_TIMELINE_CHANGED)||
                events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)||events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)||
                events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)||events.contains(Player.EVENT_VOLUME_CHANGED))routeRevision++
            syncNativeWakeLock()
            if(events.contains(Player.EVENT_IS_PLAYING_CHANGED)||events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED)||
                events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)||
                events.contains(Player.EVENT_TIMELINE_CHANGED)||
                events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)||
                events.contains(Player.EVENT_PLAYER_ERROR)||
                events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)||
                events.contains(Player.EVENT_POSITION_DISCONTINUITY)||events.contains(Player.EVENT_VOLUME_CHANGED)){
                handler.post { applyRequestedMode();reconcileBackend() }
            }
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

    private fun detachTelemetry(player:ExoPlayer){
        trackTelemetry?.let{player.removeAnalyticsListener(it);it.close()}
        trackTelemetry=null
    }
    private fun attach(player:ExoPlayer){
        trackTelemetry=AudioTrackTelemetry().also{player.addAnalyticsListener(it)}
        preloader=NextTrackPreloader(this,player,activeBuffer,preloadMemory)
        player.addListener(listener)
        if(activeMode.usesEffects) crossfade=LocalCrossfade(this,player,primaryBass,preloadFactory)
        else {
            DspStatus.publish("Bypassed in Hi-Res mode.")
            EqualizerStatus.publish(EqStatus("Bypassed in Hi-Res mode."))
            CrossfadeStatus.publish("Bypassed in Hi-Res mode.")
        }
    }
    private fun modeMessage()=if((session?.player as? DesktopSessionPlayer)?.rawDeviceId!=null)
        "Rust raw USB: exact float mixer required; DAC bits unverified."
        else if((session?.player as? DesktopSessionPlayer)?.rangeMode==true)
        "Desktop Rust DSP: HTTPS FLAC range, float PCM, Android mixer."
        else if(session?.player is DesktopSessionPlayer)
        "Desktop Rust DSP: local float PCM, Android mixer."
        else if(activeMode==OutputMode.HI_RES)
        "Hi-Res preferred: float PCM where supported; app DSP, EQ and crossfade bypassed."
        else "Standard DSP playback."
    private fun applyRequestedMode(){
        val current=session ?: return
        if(switching||destroying)return
        if(current.player is DesktopSessionPlayer){reconcileBackend();return}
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
            val transfer=queueTransfer(old)?:return
            val items=transfer.items
            val index=transfer.index
            val position=old.currentPosition.coerceAtLeast(0L)
            val parameters=requested.playback(old.playbackParameters.speed,old.playbackParameters.pitch)
            val next=createPlayer(requested,requestedBuffer)
            replacement=next
            if(index in items.indices)next.setMediaItems(items,index,position)
            next.repeatMode=old.repeatMode
            installShuffle(next,transfer)
            next.playbackParameters=PlaybackParameters(parameters.first,parameters.second)
            // Never raise user volume or auto-start a stream when changing mode.
            crossfade?.close();crossfade=null
            preloader?.close();preloader=null
            next.volume=old.volume
            next.playWhenReady=false
            old.removeListener(listener)
            detachTelemetry(old)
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

    private fun playlist(player:Player)=List(player.mediaItemCount){player.getMediaItemAt(it)}
    private fun queueTransfer(player:Player):QueueTransfer<MediaItem>?{
        if(player is DesktopSessionPlayer)return player.queueTransfer().takeIf{it.valid()}
        val items=playlist(player)
        if(items.isEmpty())return QueueTransfer(emptyList(),-1)
        val order=if(player.shuffleModeEnabled){
            val timeline=player.currentTimeline
            if(timeline.windowCount!=items.size)return null
            val indices=ArrayList<Int>(items.size)
            var i=timeline.getFirstWindowIndex(true)
            while(i!=C.INDEX_UNSET&&indices.size<items.size){
                if(i !in items.indices)return null
                indices.add(i)
                i=timeline.getNextWindowIndex(i,Player.REPEAT_MODE_OFF,true)
            }
            if(i!=C.INDEX_UNSET)return null
            indices.toList()
        }else null
        return QueueTransfer(items,player.currentMediaItemIndex,order).takeIf{it.valid()}
    }
    private fun installShuffle(player:ExoPlayer,transfer:QueueTransfer<MediaItem>){
        transfer.order?.let{
            player.setShuffleOrder(androidx.media3.exoplayer.source.ShuffleOrder.DefaultShuffleOrder(
                it.toIntArray(),System.nanoTime()))
        }
        player.shuffleModeEnabled=transfer.order!=null
    }
    private fun localQueue(items:List<MediaItem>):Boolean=items.isNotEmpty()&&items.all{item->
        val local=item.localConfiguration
        local!=null&&SourceCompatibility.localCandidate(local.uri.scheme,local.uri.authority)&&
            local.drmConfiguration==null&&local.adsConfiguration==null&&local.subtitleConfigurations.isEmpty()
    }
    private fun rangeQueue(items:List<MediaItem>):Boolean=items.isNotEmpty()&&
        items.all{DesktopSessionPlayer.rangeCandidate(it)}
    private fun supportedNativeQueue(player:DesktopSessionPlayer,items:List<MediaItem>):Boolean=
        if(player.rangeMode)rangeQueue(items) else localQueue(items)
    private fun commonNativeConfig(rangeMode:Boolean=false):Boolean=NativePlaybackLifecycle.configEligible(
        activeBuffer==BufferProfile.BALANCED,
        modeSettings.load()==activeMode&&modeSettings.buffer()==activeBuffer,
        PreloadSettings(this).enabled(),rangeMode)
    private fun eligibleMode(rangeMode:Boolean=false):Boolean=activeMode==OutputMode.DSP&&commonNativeConfig(rangeMode)
    private fun eligibleRawId(player:Player):Int?{
        val selected=UsbMixerStatus.request.value
        return selected.takeIf{commonNativeConfig()&&RawServicePolicy.candidate(Build.VERSION.SDK_INT,
            activeMode==OutputMode.HI_RES,activeBuffer==BufferProfile.BALANCED,
            PreloadSettings(this).enabled(),player.volume,selected)}
    }
    private fun routeKey(old:ExoPlayer):RouteKey?{
        val hasPlayed=observeStartup(old)
        val rawId=eligibleRawId(old)
        if(!NativePlaybackLifecycle.canProbe(old.playWhenReady,old.isPlaying,old.currentPosition,old.duration,
                initialBuffering=old.playbackState==Player.STATE_BUFFERING,
                suppressed=old.playbackSuppressionReason!=Player.PLAYBACK_SUPPRESSION_REASON_NONE,
                hasPlayed=hasPlayed)||
            old.playerError!=null||
            !NativeCore.available||(!eligibleMode(true)&&rawId==null)||old.mediaItemCount !in 1..ResumeQueue.LIMIT)return null
        val transfer=queueTransfer(old)?:return null
        val items=transfer.items
        if(items==blockedQueue||transfer.index !in items.indices)return null
        val range=rawId==null&&eligibleMode(true)&&rangeQueue(items)
        if(!range&&(!localQueue(items)||(rawId==null&&!eligibleMode())))return null
        // The existing local probe cannot inspect HTTPS resources. A direct
        // FLAC candidate must pass the native range/decoder validation on its
        // own worker. Never transfer a known out-of-bounds position.
        val position=old.currentPosition.coerceAtLeast(0)
        if(range&&(position>=43_200_000L||(old.duration>0&&position>=old.duration)))return null
        return RouteKey(transfer,position,old.playWhenReady,routeRevision,rawId,range)
    }
    private fun syncNativeWakeLock(renew:Boolean=false){
        val player=session?.player
        val keep=NativePlaybackLifecycle.keepCpu(player is DesktopSessionPlayer,player?.playWhenReady==true,
            player?.playbackState==Player.STATE_READY||player?.playbackState==Player.STATE_BUFFERING,
            player===frozen||switching,destroying)
        if(!keep){
            nativeWakeLock?.let{if(it.isHeld)runCatching{it.release()}}
            return
        }
        // A timed, non-reference-counted partial lock is refreshed by the
        // existing checkpoint only while native playback is requested.
        runCatching{
            val lock=nativeWakeLock?:(getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK,"MusicKioku:NativePlayback")
                .apply{setReferenceCounted(false)}.also{nativeWakeLock=it}
            if(renew||!lock.isHeld)lock.acquire(30000L)
        }
    }
    private fun cancelProbe(){
        probeJob?.cancel();probeJob=null;probeGate.reset()
    }
    private fun reconcileBackend(){
        if(switching||destroying)return
        val current=session?:return
        val old=current.player
        if(old is DesktopSessionPlayer){
            val items=old.queueTransfer().items
            val supported=supportedNativeQueue(old,items)
            val problem=when{
                old===frozen->fallbackReason
                old.playerError!=null->"Rust source or output failed; Media3 fallback."
                !supported->"Queue includes an unsupported source; Media3 fallback."
                old.rawDeviceId!=null&&!RawServicePolicy.sameSelection(old.rawDeviceId,UsbMixerStatus.request.value)->
                    "Raw USB selection changed; playback paused."
                old.rawDeviceId!=null&&eligibleRawId(old)!=old.rawDeviceId&&!old.playWhenReady->"Output configuration changed."
                old.rawDeviceId==null&&!eligibleMode(old.rangeMode)&&!old.playWhenReady->"Output configuration changed."
                else->null
            }
            if(problem!=null){
                if(frozen!==old){
                    if(old.playerError!=null||!supported)blockedQueue=items
                    fallbackReason=problem;frozen=old;old.freezeForHandoff()
                }
                if(!old.outputStopped){
                    handler.removeCallbacks(retryFallback);handler.postDelayed(retryFallback,100L)
                    return
                }
                fallbackToMedia3(old)
            }
            return
        }
        if(old !is ExoPlayer)return
        if(probeJob?.isCompleted==true)probeJob=null
        val key=routeKey(old)
        if(key==null){if(probeJob!=null)cancelProbe();return}
        val ticket=probeGate.begin(key)?:return
        probeJob?.cancel()
        if(key.rangeMode){
            // No synchronous network I/O on the main looper and no
            // duplicate preflight download. The native worker validates
            // the HTTPS range response, strong validator and FLAC metadata.
            probeJob=null
            if(probeGate.accept(ticket,routeKey(old)))activateRust(old,key,null)
            return
        }
        probeJob=outputScope.launch{
            val uri=key.items[key.index].localConfiguration?.uri?:return@launch
            val probePosition=old.currentPosition.coerceAtLeast(0L)
            val format=DesktopSourceProbe.inspect(this@PlaybackService,uri,probePosition)
            if(destroying||session?.player!==old||!probeGate.accept(ticket,routeKey(old)))return@launch
            probeJob=null
            val rawId=key.rawDeviceId
            if(rawId!=null){
                if(format!=null&&RawServicePolicy.source(format.sampleRate,format.channels,format.durationMs,
                    old.currentPosition.coerceAtLeast(0),RawAudioTrackOutput.hasExactProfile(this@PlaybackService,rawId,format.sampleRate)))
                    activateRust(old,key,format)
            }else if(SourceCompatibility.choose(NativeCore.available,true,true,format,old.currentPosition.coerceAtLeast(0),false)==
                SourceCompatibility.Backend.RUST_LOCAL)activateRust(old,key,format!!)
        }
    }
    private fun activateRust(old:ExoPlayer,key:RouteKey,format:SourceCompatibility.Format?){
        val current=session?:return
        if(current.player!==old||routeKey(old)!=key)return
        val position=old.currentPosition.coerceAtLeast(0)
        if(!key.rangeMode&&(format==null||position>=format.durationMs))return
        if(key.rangeMode&&(position>=43_200_000L||(old.duration>0&&position>=old.duration)))return
        switching=true
        var replacement:DesktopSessionPlayer?=null
        try{
            val next=DesktopSessionPlayer(this,key.rawDeviceId,key.rangeMode)
            replacement=next
            if(!next.adoptQueue(key.queue,position))throw IllegalStateException("Invalid native queue transfer")
            next.repeatMode=old.repeatMode
            next.playbackParameters=old.playbackParameters
            next.volume=old.volume
            // Recheck after allocating the replacement: the old player may
            // now have become ready. Never cut over an already-playing source.
            if(current.player!==old||routeKey(old)!=key){
                next.release();replacement=null;return
            }
            // During startup buffering, honor an existing Play intent only
            // after the old sink and shadow player are released.
            if(key.playing)old.pause()
            crossfade?.close();crossfade=null
            preloader?.close();preloader=null
            old.removeListener(listener);detachTelemetry(old)
            try{current.setPlayer(next)}catch(e:Exception){attach(old);throw e}
            replacement=null
            val released=runCatching{old.release()}.isSuccess
            next.addListener(listener)
            AudioOutputStatus.sinkInput(null)
            if(key.rawDeviceId!=null){
                // Release only Media3's owned mixer preference. The raw worker
                // will independently acquire and verify its exact profile.
                usbMixer.clear()
                DspStatus.publish("Bypassed in Rust raw USB mode.")
                EqualizerStatus.publish(EqStatus("Bypassed in Rust raw USB mode."))
                CrossfadeStatus.publish("Bypassed in Rust raw USB mode.")
                PreloadStatus.publish(PreloadReport("Raw output opens each track separately."))
            }else if(key.rangeMode){
                DspStatus.publish("Desktop Rust DSP: waiting for HTTPS FLAC PCM.")
                EqualizerStatus.publish(EqStatus("Waiting for native PCM."))
                CrossfadeStatus.publish("Online FLAC gapless; overlap not yet supported.")
                PreloadStatus.publish(PreloadReport("Waiting for online next track."))
            }else{
                DspStatus.publish("Desktop Rust DSP: waiting for local PCM.")
                EqualizerStatus.publish(EqStatus("Waiting for native PCM."))
                CrossfadeStatus.publish("Desktop Rust mixer.")
                PreloadStatus.publish(PreloadReport("Native next-source preparation."))
            }
            if(released&&key.playing)next.play()
            if(!released){
                // Do not start a second sink if release threw. Fall back only
                // after freezing the native controller; keep playback paused.
                blockedQueue=key.items;fallbackReason="Previous output release failed.";frozen=next;next.freezeForHandoff()
            }
            save(next)
            val message=if(!released)"Previous output release failed; playback stopped."
                else if(key.playing&&!next.playWhenReady)modeMessage()+" Press Play to resume (audio focus unavailable)."
                else modeMessage()
            OutputModeStatus.publish(OutputModeState(activeMode,activeMode,message,activeBuffer,activeBuffer))
        }catch(_:Exception){
            replacement?.let{runCatching{it.release()}}
            blockedQueue=key.items
        }finally{switching=false;syncNativeWakeLock()}
    }
    private fun fallbackToMedia3(old:DesktopSessionPlayer){
        val current=session?:return
        if(current.player!==old||!old.outputStopped)return
        switching=true
        var replacement:ExoPlayer?=null
        try{
            val transfer=queueTransfer(old)?:return
            val items=transfer.items
            val index=transfer.index
            val requested=modeSettings.load();val buffer=modeSettings.buffer()
            val params=requested.playback(old.playbackParameters.speed,old.playbackParameters.pitch)
            val next=createPlayer(requested,buffer)
            replacement=next
            if(index in items.indices)next.setMediaItems(items,index,old.currentPosition.coerceAtLeast(0))
            next.repeatMode=old.repeatMode
            installShuffle(next,transfer)
            next.playbackParameters=PlaybackParameters(params.first,params.second)
            next.volume=old.volume;next.playWhenReady=false
            old.removeListener(listener)
            try{current.setPlayer(next)}catch(e:Exception){old.addListener(listener);throw e}
            replacement=null
            activeMode=requested;activeBuffer=buffer
            old.release();frozen=null
            AudioOutputStatus.sinkInput(null);AudioTrackStatus.publish(AudioTrackStats())
            attach(next);save(next)
            OutputModeStatus.publish(OutputModeState(requested,activeMode,fallbackReason+" Press Play to resume.",buffer,activeBuffer))
            probeGate.reset()
        }catch(_:Exception){
            replacement?.let{runCatching{it.release()}}
            OutputModeStatus.publish(OutputModeState(modeSettings.load(),activeMode,
                "Output handoff failed; playback remains stopped.",modeSettings.buffer(),activeBuffer))
            // Retry only on the normal checkpoint or a user settings change.
        }finally{switching=false;syncNativeWakeLock()}
    }

    override fun onCreate() {
        super.onCreate()
        stateStore = PlaybackStateStore(this)
        preloadFactory=PreloadSourceFactory(this,preloadMemory)
        outputMonitor = AudioOutputMonitor(this)
        UsbMixerStatus.select(null)
        usbMixer=UsbMixerPreference(this)
        outputScope.launch{UsbMixerStatus.request.collect{
            if((session?.player as? DesktopSessionPlayer)?.rawDeviceId==null)usbMixer.reconcile()
            handler.post{reconcileBackend()}
        }}
        modeSettings = OutputModeSettings(this)
        activeMode=modeSettings.load()
        activeBuffer=modeSettings.buffer()
        dsp = MusicDspProcessor(this)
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
                    // Restore the saved permutation before enabling shuffle.
                    // Legacy snapshots without a permutation retain old behavior.
                    if (restored.order != null) {
                        installShuffle(player, QueueTransfer(items, restored.index, restored.order))
                    } else player.shuffleModeEnabled = restored.shuffle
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
        handler.post{reconcileBackend()}
    }

    private fun save(player: Player) {
        // Keep the last good checkpoint if a transient timeline is invalid.
        // Rust exports canonical order; Media3 exports its explicit permutation.
        val transfer = queueTransfer(player) ?: return
        val next = if (transfer.items.isEmpty()) null else
            ResumeQueue.capture(transfer.items.map { it.mediaId }, transfer.index, player.currentPosition,
                player.playbackParameters.speed, player.playbackParameters.pitch,
                transfer.order != null, player.repeatMode, transfer.order) ?: return
        if (next != lastState) {
            stateStore.save(next)
            lastState = next
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        destroying=true;syncNativeWakeLock();nativeWakeLock=null;cancelProbe()
        handler.removeCallbacksAndMessages(null)
        modeSettings.prefs.unregisterOnSharedPreferenceChangeListener(modeListener)
        crossfade?.close()
        crossfade = null
        preloader?.close();preloader=null
        session?.let {
            val player=it.player
            player.removeListener(listener)
            (player as? ExoPlayer)?.let{detachTelemetry(it)}
            save(player)
            it.release()
            player.release()
            dsp.close()
        }
        outputScope.cancel()
        usbMixer.close()
        outputMonitor.close()
        OutputModeStatus.publish(OutputModeState(requested=modeSettings.load(),requestedBuffer=modeSettings.buffer()))
        session = null
        super.onDestroy()
    }
}
