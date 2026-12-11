package io.github.akaisin.musickioku

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioFocusRequest
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.net.URI
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.*

/** MediaSession-facing bridge for local and explicitly selected HTTPS Rust transport.
 * Construct on main and release before another player owns output.
 * Selected by PlaybackService for conservatively preflighted, paused local queues.
 * The service owns exclusive output handoff and fallback.
 */
@UnstableApi
internal class DesktopSessionPlayer(context:Context,internal val rawDeviceId:Int?=null,
    internal val rangeMode:Boolean=false):SimpleBasePlayer(Looper.getMainLooper()) {
    init{require(!rangeMode||rawDeviceId==null)}
    companion object{
        /** Native HTTPS routing requires an explicit supported format. */
        fun rangeCandidate(item:MediaItem):Boolean{
            val config=item.localConfiguration?:return false
            if(DirectAudioSource.Format.fromMime(config.mimeType)==null||
                config.drmConfiguration!=null||config.adsConfiguration!=null||
                config.subtitleConfigurations.isNotEmpty())return false
            if(item.clippingConfiguration!=MediaItem.ClippingConfiguration.UNSET)return false
            return DirectAudioSource.validHttps(config.uri.toString())
        }
    }
    private val app=context.applicationContext
    private val handler=Handler(Looper.getMainLooper())
    private val engine=DesktopPlaybackController(app,rawDeviceId)
    private val queue=SessionQueue<MediaItem>()
    internal fun queueTransfer()=queue.transfer()
    /** Service-only import before the new player acquires audio focus. */
    internal fun adoptQueue(snapshot:QueueTransfer<MediaItem>,positionMs:Long):Boolean{
        if(disposed||prepared||active!=null||wantPlay||
            (rangeMode&&!snapshot.items.all(::rangeCandidate))||!queue.adopt(snapshot))return false
        pos=positionMs.coerceAtLeast(0);duration=0;error=null;status=Player.STATE_IDLE
        invalidateState();return true
    }
    private val audio=app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focus:AudioFocusRequest?=null
    private var focusGeneration=0L
    private var wantPlay=false
    private var prepared=false
    private var active:Long?=null
    private var heardGeneration=1L
    private val cueScope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val cueIo=Dispatchers.IO.limitedParallelism(1)
    private val fadeSettings=CrossfadeSettings(app)
    private val rangePreloadSettings=PreloadSettings(app)
    private val lowRam=app.getSystemService(android.app.ActivityManager::class.java)?.isLowRamDevice ?: true
    private data class CueKey(val offer:NextLocalOffer,val current:android.net.Uri,val duration:Long,val config:CrossfadeConfig)
    private var cueKey:CueKey?=null
    private var cueJob:Job?=null
    private var cueAnalysis:CueAnalysis?=null
    private var status=Player.STATE_IDLE
    private var reason=Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
    private var pos=0L
    private var duration=0L
    private var error:PlaybackException?=null
    private var repeat=Player.REPEAT_MODE_OFF
    private var level=1f
    private var params=PlaybackParameters.DEFAULT
    private var disposed=false
    private var frozen=false
    private val recovery=OutputRecovery()
    internal val outputStopped get()=engine.outputStopped
    /** Freeze without losing the queue. The service must wait for worker exit
     * before handing output ownership to another player. Main looper only. */
    internal fun freezeForHandoff(){
        if(frozen)return
        captureRestartPosition()
        frozen=true;wantPlay=false;prepared=false
        active=null;clearCue();engine.offerNext(null);engine.close();status=Player.STATE_IDLE
        dropFocus();invalidateState()
    }
    private val noisy=object:BroadcastReceiver(){
        override fun onReceive(context:Context?,intent:Intent?){
            if(!disposed&&!frozen&&intent?.action==AudioManager.ACTION_AUDIO_BECOMING_NOISY){
                suspendForRouteLoss()
            }
        }
    }
    private val devices=object:AudioDeviceCallback(){
        override fun onAudioDevicesRemoved(removedDevices:Array<out AudioDeviceInfo>){
            val id=active?:return
            if(!disposed&&!frozen&&OutputRecovery.removed(engine.routeId(id),removedDevices.map{it.id}.toIntArray())){
                suspendForRouteLoss()
            }
        }
    }
    private val poll=object:Runnable{
        override fun run(){
            if(disposed)return
            val s=engine.state
            if(active==s.id){
                if(s.generation!=heardGeneration){
                    val index=queue.items.indexOfFirst{it.uid==s.trackUid}
                    if(index<0){fail("Queued source was removed during handoff");invalidateState();handler.postDelayed(this,100L);return}
                    queue.select(index);heardGeneration=s.generation
                }
                pos=s.positionMs;duration=s.durationMs
                when(s.state){
                    PlaybackCommands.State.PREPARING->status=Player.STATE_BUFFERING
                    PlaybackCommands.State.PLAYING->status=Player.STATE_READY
                    PlaybackCommands.State.PAUSED->{
                        status=Player.STATE_READY
                        if(rawDeviceId!=null){
                            // A PAUSED report precedes cleanup. Wait for the
                            // worker's terminal acknowledgement before reopening.
                            if(engine.releasedPause(s.id)){
                                active=null
                                if(wantPlay&&focus!=null)startSelected() else dropFocus()
                            }
                        }else if(!wantPlay)dropFocus()
                    }
                    PlaybackCommands.State.ENDED->{
                        active=null
                        if(wantPlay&&queue.advance(repeat)){
                            pos=0;duration=0;startSelected()
                        }else{
                            wantPlay=false;status=Player.STATE_ENDED
                            reason=Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
                            dropFocus()
                        }
                    }
                    PlaybackCommands.State.ERROR,PlaybackCommands.State.CLOSED->{
                        engine.rejectedSelection(s.id)?.let{r->
                            val i=queue.items.indexOfFirst{it.uid==r.uid}
                            if(i>=0){queue.select(i);pos=r.atMs;duration=0}
                        }
                        val failure=engine.failure(s.id)
                        val cause=when(failure){
                            PcmOutputPump.Result.DEVICE_LOST->OutputRecovery.Cause.DEVICE_LOST
                            PcmOutputPump.Result.STALLED->OutputRecovery.Cause.STALLED
                            else->OutputRecovery.Cause.OTHER
                        }
                        if(!rangeMode&&rawDeviceId==null&&engine.rejectedSelection(s.id)==null&&s.state==PlaybackCommands.State.ERROR&&
                            recovery.tryRetry(s.trackUid,pos,duration,cause)){
                            // The previous worker call already returned and released
                            // its sink. Reprepare at the last heard position, paused.
                            wantPlay=false;reason=Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
                            dropFocus();stopSource();startSelected()
                        }else fail("Rust playback failed")
                    }
                    else->Unit
                }
            }
            refreshNext()
            invalidateState()
            handler.postDelayed(this,100L)
        }
    }
    init{
        val filter=IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
        if(Build.VERSION.SDK_INT>=33)app.registerReceiver(noisy,filter,Context.RECEIVER_NOT_EXPORTED)
        else app.registerReceiver(noisy,filter)
        runCatching{audio.registerAudioDeviceCallback(devices,handler)}
        handler.post(poll)
    }
    private fun done():ListenableFuture<*> = Futures.immediateVoidFuture()
    private fun takeFocus():Boolean{
        if(focus!=null)return true
        val generation=++focusGeneration
        val request=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setWillPauseWhenDucked(true)
            .setOnAudioFocusChangeListener({change->
                if(!disposed&&generation==focusGeneration&&focus!=null&&change<0){
                    pauseFor(Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
                    invalidateState()
                }
            },handler).build()
        return if(audio.requestAudioFocus(request)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED){
            focus=request;true
        }else false
    }
    private fun dropFocus(){
        focusGeneration++
        focus?.let{audio.abandonAudioFocusRequest(it)}
        focus=null
    }
    private fun pauseFor(why:Int){
        wantPlay=false;reason=why
        if(rangeMode){
            // Network reads may block the output worker. Cancel the session
            // instead of waiting for the local pause ramp; resume reopens
            // at the latest reported heard position with a new request ID.
            captureRestartPosition();stopSource();dropFocus()
            if(prepared){status=Player.STATE_READY;error=null}
            return
        }
        val immediate=rawDeviceId!=null||why!=Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
        engine.offerNext(null);clearCue()
        val accepted=engine.pause(immediate)
        // Keep audio focus during the ordinary ramp, but never after focus
        // loss/noisy output. The poll releases it once the sink is paused.
        if(!accepted||(immediate&&(rawDeviceId==null||why!=Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)))dropFocus()
    }
    private fun suspendForRouteLoss(){
        if(frozen||disposed)return
        val id=active
        val s=engine.state
        if(id!=null&&s.id==id){
            val i=queue.items.indexOfFirst{it.uid==s.trackUid}
            if(i>=0){queue.select(i);pos=s.positionMs;duration=s.durationMs}
            if(duration>0)pos=pos.coerceIn(0L,duration-1)
        }
        // Stop instead of allowing queued frames to drain into a new route.
        // A later explicit Play starts a fresh sink, using the same worker.
        wantPlay=false;reason=Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY
        stopSource();dropFocus();prepared=false;status=Player.STATE_IDLE
        invalidateState()
    }
    private fun clearCue(){
        cueKey=null;cueJob?.cancel();cueJob=null;cueAnalysis=null
    }
    private fun refreshNext(){
        if(frozen||rawDeviceId!=null)return
        if(rangeMode){
            // Only offer a candidate once the current generation is heard.
            // A queue edit/repeat change replaces this one immutable offer.
            // Online gapless is EOF-only: no local cue scans or overlap.
            val id=active
            val s=engine.state
            val candidate=if(wantPlay&&id!=null&&s.id==id&&
                s.state==PlaybackCommands.State.PLAYING&&s.generation==heardGeneration)
                queue.peekNextFor(s.trackUid,repeat) else null
            val uri=candidate?.item?.localConfiguration?.uri
            engine.offerNext(if(id!=null&&candidate!=null&&uri!=null&&rangeCandidate(candidate.item)&&
                DirectAudioSource.Format.fromMime(candidate.item.localConfiguration?.mimeType)==DirectAudioSource.Format.FLAC)
                NextLocalOffer(id,heardGeneration,candidate.uid,uri,
                    fullPreload=NativePlaybackLifecycle.fullRangePreload(rangePreloadSettings.enabled(),lowRam)) else null)
            return
        }
        val id=active
        val candidate=queue.peekNext(repeat)
        val uri=candidate?.item?.localConfiguration?.uri
        val current=queue.current?.item?.localConfiguration?.uri
        val offer=if(wantPlay&&id!=null&&candidate!=null&&uri!=null)
            NextLocalOffer(id,heardGeneration,candidate.uid,uri) else null
        val config=fadeSettings.load()
        // Desktop scans the last 30 seconds within 60 seconds of EOF.
        val key=if(offer!=null&&current!=null&&duration>0&&duration-pos<=60000L&&
            (config.enabled||config.automix))CueKey(offer,current,duration,config) else null
        if(key!=cueKey){
            clearCue();cueKey=key
            if(key!=null){
                cueJob=cueScope.launch{
                    val found=withContext(cueIo){
                        suspend fun <T> safe(block:suspend()->T):T?=try{block()}catch(e:CancellationException){throw e}catch(_:Exception){null}
                        val base=if(key.config.enabled)key.config.durationMs.toInt() else 6000
                        val tail=safe{DesktopCueProbe.tail(app,key.current,key.duration,base)}
                        val lead=safe{DesktopCueProbe.intro(app,key.offer.uri,key.config.automix)}?:0L
                        CueAnalysis(tail?.silenceMs?:0L,tail?.fadeMs?:0L,
                            if(key.config.automix)tail?.transitionMs?.toInt()?:base else base,
                            lead,key.config.automix)
                    }
                    if(cueKey==key&&!disposed){cueAnalysis=found;refreshNext()}
                }
            }
        }
        engine.offerNext(offer?.copy(cue=cueAnalysis?.takeIf{key!=null},speed=params.speed))
    }
    private fun stopSource(){
        active=null;clearCue();engine.offerNext(null);engine.stop()
    }
    private fun captureRestartPosition(){
        if(rawDeviceId==null&&!rangeMode)return
        val s=engine.state
        if(active!=s.id)return
        // A gapless boundary may have reached the sink since the last
        // main-looper poll. Capture its actual heard UID before pausing
        // or freezing, rather than reopening the previous track.
        if(rangeMode&&s.generation>heardGeneration){
            val index=queue.items.indexOfFirst{it.uid==s.trackUid}
            if(index>=0){queue.select(index);heardGeneration=s.generation}
        }
        if(queue.current?.uid==s.trackUid){
            pos=s.positionMs;duration=s.durationMs
        }
    }
    private fun fail(message:String){
        captureRestartPosition()
        stopSource();wantPlay=false;prepared=false;status=Player.STATE_IDLE
        error=PlaybackException(message,null,PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        dropFocus()
    }
    private fun startSelected(){
        if(frozen)return
        val item=queue.current?.item
        val uri=item?.localConfiguration?.uri
        if(uri==null||!NativeCore.available||
            (rangeMode&& !rangeCandidate(item))||
            (!rangeMode&&!SourceCompatibility.localCandidate(uri.scheme,uri.authority))){
            fail("Unsupported Rust source");return
        }
        val uid=queue.current?.uid?:return
        // Raw leases are opened only after explicit Play acquires focus.
        // A paused seek or prepare merely records the requested position.
        if((rawDeviceId!=null||rangeMode)&&!wantPlay){
            prepared=true;status=Player.STATE_READY;error=null;return
        }
        if(rawDeviceId!=null&&(level!=1f||!RawServicePolicy.sameSelection(rawDeviceId,UsbMixerStatus.request.value))){
            fail("Raw output selection or volume changed; Hi-Res fallback required");return
        }
        if((rawDeviceId!=null||rangeMode)&&duration>0)pos=pos.coerceIn(0L,duration-1)
        val started=if(rangeMode){
            val format=DirectAudioSource.Format.fromMime(item.localConfiguration?.mimeType)
            format!=null&&engine.playRange(uri,format,48000,pos,initiallyPaused=!wantPlay,trackUid=uid)
        }else engine.play(uri,48000,pos,initiallyPaused=!wantPlay,trackUid=uid)
        if(!started){
            fail("Rust controller unavailable");return
        }
        active=engine.state.id;heardGeneration=1L;status=Player.STATE_BUFFERING;prepared=true;error=null
        refreshNext()
    }
    private fun changedSelection(old:Long?){
        if(old==queue.current?.uid){refreshNext();return}
        stopSource();pos=0;duration=0;error=null
        if(queue.current==null){
            prepared=false;wantPlay=false;status=Player.STATE_IDLE;dropFocus()
        }else if(prepared||wantPlay)startSelected()
        else status=Player.STATE_IDLE
    }
    override fun getState():State{
        val items=queue.items.map{e->
            val d=if(e.uid==queue.current?.uid&&duration>0)duration*1000L else C.TIME_UNSET
            MediaItemData.Builder(e.uid).setMediaItem(e.item).setDurationUs(d)
                .setIsSeekable(d!=C.TIME_UNSET).build()
        }
        val available=Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE,Player.COMMAND_PREPARE,Player.COMMAND_STOP,Player.COMMAND_RELEASE,
            Player.COMMAND_GET_AUDIO_ATTRIBUTES,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,Player.COMMAND_GET_TIMELINE,Player.COMMAND_GET_METADATA,
            Player.COMMAND_SET_MEDIA_ITEM,Player.COMMAND_CHANGE_MEDIA_ITEMS,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
            Player.COMMAND_SEEK_TO_MEDIA_ITEM,Player.COMMAND_SEEK_TO_NEXT,Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS,Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SET_REPEAT_MODE,Player.COMMAND_SET_SHUFFLE_MODE,Player.COMMAND_GET_VOLUME,Player.COMMAND_SET_VOLUME,
            Player.COMMAND_SET_SPEED_AND_PITCH
        ).build()
        return State.Builder().setAvailableCommands(available).setPlaylist(items)
            .setCurrentMediaItemIndex(if(queue.index>=0)queue.index else C.INDEX_UNSET)
            .setPlaybackState(if(items.isEmpty())Player.STATE_IDLE else status)
            .setPlayWhenReady(wantPlay,reason).setRepeatMode(repeat).setShuffleModeEnabled(queue.shuffled)
            .setPlayerError(error).setIsLoading(status==Player.STATE_BUFFERING)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build())
            .setVolume(level).setPlaybackParameters(params).setContentPositionMs(PositionSupplier{pos})
            .setContentBufferedPositionMs(PositionSupplier{pos})
            .setTotalBufferedDurationMs(PositionSupplier.ZERO).build()
    }
    override fun handleSetPlayWhenReady(playWhenReady:Boolean):ListenableFuture<*>{
        if(frozen)return done()
        reason=Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
        if(!playWhenReady)pauseFor(reason)
        else if(queue.current!=null&&takeFocus()){
            wantPlay=true
            if(active==null){if(status==Player.STATE_ENDED)pos=0;startSelected()}
            else engine.resume()
        }
        return done()
    }
    override fun handlePrepare():ListenableFuture<*>{
        if(frozen)return done()
        if(queue.current!=null&&active==null){
            if(status==Player.STATE_ENDED)pos=0
            startSelected()
        }
        return done()
    }
    override fun handleStop():ListenableFuture<*>{
        stopSource();recovery.reset();wantPlay=false;prepared=false;status=Player.STATE_IDLE;error=null
        dropFocus();return done()
    }
    override fun handleSetMediaItems(mediaItems:MutableList<MediaItem>,startIndex:Int,startPositionMs:Long):ListenableFuture<*>{
        val shuffled=queue.shuffled
        stopSource();recovery.reset();queue.set(mediaItems,startIndex)
        if(shuffled)queue.setShuffle(true,::shuffleOrder)
        pos=startPositionMs.coerceAtLeast(0);duration=0;error=null
        if(queue.current==null){wantPlay=false;prepared=false;dropFocus();status=Player.STATE_IDLE}
        else if(prepared||wantPlay)startSelected()
        else status=Player.STATE_IDLE
        return done()
    }
    override fun handleAddMediaItems(index:Int,mediaItems:MutableList<MediaItem>):ListenableFuture<*>{
        val old=queue.current?.uid;queue.add(index,mediaItems);changedSelection(old);return done()
    }
    override fun handleMoveMediaItems(fromIndex:Int,toIndex:Int,newIndex:Int):ListenableFuture<*>{
        queue.move(fromIndex,toIndex,newIndex);refreshNext();return done()
    }
    override fun handleRemoveMediaItems(fromIndex:Int,toIndex:Int):ListenableFuture<*>{
        engine.cancelManual();val old=queue.current?.uid;queue.remove(fromIndex,toIndex);changedSelection(old);return done()
    }
    override fun handleSeek(mediaItemIndex:Int,positionMs:Long,seekCommand:Int):ListenableFuture<*>{
        if(mediaItemIndex !in queue.items.indices)return done()
        val old=queue.current?.uid
        val selected=queue.items[mediaItemIndex]
        val selectedUri=selected.item.localConfiguration?.uri
        // Explicit cross-track selection is committed by the output worker.
        // Do not change queue metadata before the decoder has opened.
        if(!rangeMode&&rawDeviceId==null&&old!=null&&old!=selected.uid&&selectedUri!=null&&active!=null){
            val config=fadeSettings.load()
            val analysis=cueAnalysis
            val base=if(config.automix)analysis?.fadeMs?:if(config.enabled)config.durationMs.toInt()else 6000
                else if(config.enabled)config.durationMs.toInt()else 0
            val fade=ManualFadePlanner.plan(base,config.automix,duration,pos,params.speed,
                analysis?.silenceMs?:0L,analysis?.naturalFadeMs?:0L)
            if(engine.manualLocal(selectedUri,selected.uid,positionMs.coerceAtLeast(0),fade)){
                clearCue();engine.offerNext(null);return done()
            }
        }
        queue.select(mediaItemIndex)
        if(old!=queue.current?.uid)duration=0
        val target=positionMs.coerceAtLeast(0).let{if(duration>0)it.coerceAtMost((duration-1).coerceAtLeast(0))else it}
        val uri=queue.current?.item?.localConfiguration?.uri
        if(rangeMode&&old!=null&&old==queue.current?.uid&&active!=null&&engine.seekRange(old,target)){
            // New request ID and clock; no old-stream report can overwrite it.
            active=engine.state.id;heardGeneration=1L;pos=target
            status=Player.STATE_BUFFERING;error=null;return done()
        }
        if(!rangeMode&&old!=null&&old==queue.current?.uid&&uri!=null&&active!=null&&engine.seekLocal(uri,old,target)){
            // Keep old position until the worker acknowledges the replacement.
            clearCue();engine.offerNext(null)
            return done()
        }
        pos=target
        stopSource();error=null
        if(prepared||wantPlay)startSelected() else status=Player.STATE_IDLE
        return done()
    }
    private fun shuffleOrder(items:List<MediaItem>):IntArray?{
        if(!NativeCore.available||items.size !in 1..20000)return null
        val artists=items.map{it.mediaMetadata.artist?.toString().orEmpty()}.toTypedArray()
        val albums=items.map{it.mediaMetadata.albumTitle?.toString().orEmpty()}.toTypedArray()
        val order=IntArray(items.size)
        return if(runCatching{NativeShuffle.order(artists,albums,order)}.getOrDefault(false))order else null
    }
    override fun handleSetShuffleModeEnabled(shuffleModeEnabled:Boolean):ListenableFuture<*>{
        queue.setShuffle(shuffleModeEnabled,::shuffleOrder)
        refreshNext()
        return done()
    }
    override fun handleSetRepeatMode(repeatMode:Int):ListenableFuture<*>{
        repeat=repeatMode;refreshNext();return done()
    }
    override fun handleSetPlaybackParameters(playbackParameters:PlaybackParameters):ListenableFuture<*>{
        if(rawDeviceId!=null){params=PlaybackParameters.DEFAULT;return done()}
        val t=RustTempoRequest.from(playbackParameters.speed,playbackParameters.pitch)
        params=PlaybackParameters(t.speed,NativeCore.pitchRatio(t.semitones))
        engine.setTempo(t);refreshNext()
        return done()
    }
    override fun handleSetVolume(volume:Float):ListenableFuture<*>{
        if(volume.isFinite()){
            level=volume.coerceIn(0f,1f)
            if(rawDeviceId!=null&&level!=1f){
                // Never silently ignore an application mute or attenuation.
                fail("Raw output requires unity app volume; paused Hi-Res fallback")
            }else engine.setVolume(level)
        }
        return done()
    }
    override fun handleRelease():ListenableFuture<*>{
        disposed=true;handler.removeCallbacks(poll);clearCue();cueScope.cancel();dropFocus()
        runCatching{app.unregisterReceiver(noisy)}
        runCatching{audio.unregisterAudioDeviceCallback(devices)}
        engine.close()
        return done()
    }
}
