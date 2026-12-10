package io.github.akaisin.musickioku

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class PreloadSettings(context:Context){
    private val prefs=context.applicationContext.getSharedPreferences("next_preload",Context.MODE_PRIVATE)
    fun enabled()=prefs.getBoolean("enabled",false)
    fun save(value:Boolean){prefs.edit().putBoolean("enabled",value).apply()}
}
data class PreloadReport(val message:String="Disabled.",val bytes:Int=0,val limit:Int=0)
object PreloadStatus{
    private val mutable=MutableStateFlow(PreloadReport())
    val state=mutable.asStateFlow()
    internal fun publish(report:PreloadReport){mutable.value=report}
}

@UnstableApi
class NextTrackPreloader(private val context:Context,private val player:Player,
    private val profile:BufferProfile,private val memory:PreloadMemory){
    private val settings=PreloadSettings(context)
    private val handler=Handler(Looper.getMainLooper())
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val lowRam=context.getSystemService(ActivityManager::class.java)?.isLowRamDevice ?: true
    private val limit=PreloadPolicy.limit(profile,lowRam)
    private var job:Job?=null
    private var attempted:Pair<Int,String>?=null
    private var generation=0L
    private var closed=false
    private val tick=object:Runnable{
        override fun run(){
            if(closed)return
            try{step()}catch(_:Exception){invalidate();publish("Preload unavailable; normal playback.")}
            if(!closed)handler.postDelayed(this,1000L)
        }
    }
    private val listener=object:Player.Listener{
        override fun onTimelineChanged(timeline:Timeline,reason:Int){
            if(reason==Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)invalidate(currentUri())
        }
        override fun onMediaItemTransition(mediaItem:androidx.media3.common.MediaItem?,reason:Int){invalidate(currentUri())}
        override fun onPositionDiscontinuity(oldPosition:Player.PositionInfo,newPosition:Player.PositionInfo,reason:Int){
            if(reason==Player.DISCONTINUITY_REASON_SEEK)invalidate(currentUri())
        }
        override fun onEvents(player:Player,events:Player.Events){
            if(events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)||events.contains(Player.EVENT_REPEAT_MODE_CHANGED)||
                events.contains(Player.EVENT_PLAYER_ERROR)||!player.playWhenReady){
                invalidate(currentUri())
            }
        }
    }
    init{player.addListener(listener);handler.post(tick)}
    private fun currentUri()=player.currentMediaItem?.localConfiguration?.uri?.toString()
    // Restrict to Android's local file/media document providers. Generic cloud
    // SAF providers, HTTP sources, and unknown-size files are not prefetched.
    private fun eligibleUri(uri:Uri?)=uri?.scheme=="content" && uri.authority in setOf(
        "com.android.externalstorage.documents","com.android.providers.media.documents","media")
    private fun publish(message:String,bytes:Int=0){PreloadStatus.publish(PreloadReport(message,bytes,limit))}
    private fun invalidate(keep:String?=null){
        generation++;attempted=null;job?.cancel();memory.invalidate(keep)
    }
    private fun step(){
        if(!settings.enabled()){invalidate();publish("Disabled.");return}
        val index=player.nextMediaItemIndex
        val current=currentUri()
        if(index !in 0 until player.mediaItemCount || player.repeatMode==Player.REPEAT_MODE_ONE){
            invalidate(current);publish("No eligible next track.");return
        }
        val item=player.getMediaItemAt(index)
        val uri=item.localConfiguration?.uri
        if(uri==null||!eligibleUri(uri)){
            invalidate(current);publish("Next source not eligible for local preload.");return
        }
        val key=index to uri.toString()
        val cached=memory.cachedBytes(key.second)
        if(cached>0 && player.playWhenReady){publish("Next track cached in RAM.",cached);return}
        if(!player.isPlaying || player.duration==C.TIME_UNSET){
            if(job?.isActive==true)invalidate(current)
            publish("Waiting for stable playback.");return
        }
        val remaining=player.duration-player.currentPosition
        val ahead=player.bufferedPosition-player.currentPosition
        if(!PreloadPolicy.eligible(remaining,ahead,player.isPlaying,current,key.second)){
            if(job?.isActive==true)invalidate(current)
            publish("Waiting until next track is near and current buffer is ready.");return
        }
        if(job?.isCompleted==false || attempted==key)return
        attempted=key
        val token=generation
        publish("Reading next local track…")
        job=scope.launch{
            val result=try{withContext(Dispatchers.IO){load(uri,limit)}}
                catch(e:CancellationException){throw e}
                catch(_:Exception){0}
            if(token==generation)publish(if(result>0)"Next track cached in RAM." else "Preload skipped; normal playback.",result)
        }
    }
    private suspend fun load(uri:Uri,limit:Int):Int{
        val contextJob=currentCoroutineContext()
        val deadline=SystemClock.elapsedRealtime()+10000L
        fun check(){
            contextJob.ensureActive()
            if(SystemClock.elapsedRealtime()>deadline)throw java.io.IOException("Preload read deadline")
        }
        check()
        val afd=context.contentResolver.openAssetFileDescriptor(uri,"r")?:return 0
        afd.use{
            val length=afd.length
            if(!PreloadPolicy.allowedLength(length,limit))return 0
            check()
            val ticket=memory.reserve(uri.toString(),length.toInt())?:return 0
            var bytes:ByteArray?=null
            try{
                afd.createInputStream().use{input->bytes=PreloadPolicy.readExact(input,length.toInt(),::check)}
                check()
                if(memory.finish(ticket,bytes))return length.toInt()
                return 0
            }finally{memory.finish(ticket,null)}
        }
    }
    fun close(){
        closed=true;handler.removeCallbacks(tick);player.removeListener(listener)
        invalidate();scope.cancel();publish("Disabled.")
    }
}
