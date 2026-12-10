package io.github.akaisin.musickioku

import android.content.Context
import android.net.Uri

/** Internal controller for the future MediaSession adapter. Only one worker
 * owns the native session and AudioTrack. The caller must hold media focus and
 * stop Media3 before using this controller. No playback is started on creation.
 *
 * Seek currently reopens a local decoder; in-place PC SeekTail and click-free
 * pause ramps are pending. The clock reports played frames at fixed 1x.
 */
internal class DesktopPlaybackController(context:Context):AutoCloseable {
    private val app=context.applicationContext
    private val commands=PlaybackCommands<Uri>()
    val state get()=commands.snapshot
    @Volatile private var volume=1f
    fun setVolume(v:Float){if(v.isFinite())volume=v.coerceIn(0f,1f)}
    private val worker=Thread({runWorker()},"MusicKioku-RustPlayback").apply{isDaemon=true;start()}
    fun play(uri:Uri,rate:Int,atMs:Long=0,initiallyPaused:Boolean=false)=commands.play(uri,rate,atMs,initiallyPaused)
    fun pause()=commands.pause(true)
    fun resume()=commands.pause(false)
    fun seek(atMs:Long)=commands.seek(atMs)
    fun stop()=commands.stop()
    override fun close(){commands.close()}
    private fun runWorker(){
        var previous=0L
        try{
            while(true){
                val r=commands.awaitNext(previous)?:return
                previous=r.id
                val result=DesktopAudioTrackOutput.playLocal(app,r.source,r.rate,r.atMs,
                    cancelled={commands.cancelled(r.id)},paused={commands.isPaused(r.id)},volume={volume},
                    onState={paused,pos,duration->
                        commands.report(r.id,if(paused)PlaybackCommands.State.PAUSED else PlaybackCommands.State.PLAYING,pos,duration)
                    })
                commands.finish(r.id,when(result){
                    PcmOutputPump.Result.COMPLETE->PlaybackCommands.State.ENDED
                    PcmOutputPump.Result.CANCELLED->PlaybackCommands.State.IDLE
                    else->PlaybackCommands.State.ERROR
                })
            }
        }catch(_:InterruptedException){
            Thread.currentThread().interrupt()
        }finally{commands.close()}
    }
}
