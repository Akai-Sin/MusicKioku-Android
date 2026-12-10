package io.github.akaisin.musickioku

/** Latest-wins mailbox. The output worker alone owns native and sink resources. */
internal class PlaybackCommands<T> {
    data class Request<T>(val id:Long,val source:T,val rate:Int,val atMs:Long)
    enum class State { IDLE, PREPARING, PLAYING, PAUSED, ENDED, ERROR, CLOSED }
    data class Snapshot(val id:Long=0,val state:State=State.IDLE,val positionMs:Long=0,val durationMs:Long=0)
    private val lock=java.lang.Object()
    private var revision=0L
    private var request:Request<T>?=null
    private var paused=false
    private var closed=false
    @Volatile var snapshot=Snapshot();private set
    fun play(source:T,rate:Int,atMs:Long=0,initiallyPaused:Boolean=false):Boolean=synchronized(lock){
        if(closed||rate !in 8000..192000||atMs<0)return@synchronized false
        paused=initiallyPaused;replace(source,rate,atMs);true
    }
    private fun replace(source:T,rate:Int,atMs:Long){
        revision++
        request=Request(revision,source,rate,atMs)
        snapshot=Snapshot(revision,State.PREPARING,atMs)
        lock.notifyAll()
    }
    fun seek(atMs:Long):Boolean=synchronized(lock){
        val r=request?:return@synchronized false
        if(closed||atMs<0||(snapshot.durationMs>0&&atMs>=snapshot.durationMs))return@synchronized false
        replace(r.source,r.rate,atMs);true
    }
    fun pause(value:Boolean):Boolean=synchronized(lock){
        if(closed||request==null)return@synchronized false
        paused=value;true
    }
    fun isPaused(id:Long):Boolean=synchronized(lock){request?.id==id&&paused}
    fun cancelled(id:Long):Boolean=synchronized(lock){closed||request?.id!=id}
    fun awaitNext(after:Long):Request<T>?=synchronized(lock){
        while(!closed&&(request==null||request!!.id<=after))lock.wait()
        if(closed)null else request
    }
    fun report(id:Long,state:State,position:Long,duration:Long):Boolean=synchronized(lock){
        if(closed||request?.id!=id)return@synchronized false
        val d=duration.coerceAtLeast(0)
        val p=position.coerceAtLeast(0).let{if(d>0)it.coerceAtMost(d)else it}
        snapshot=Snapshot(id,state,p,d);true
    }
    fun finish(id:Long,state:State){synchronized(lock){
        if(closed||request?.id!=id)return@synchronized
        snapshot=snapshot.copy(state=state,positionMs=if(state==State.ENDED&&snapshot.durationMs>0)snapshot.durationMs else snapshot.positionMs)
        request=null;paused=false
    }}
    fun stop(){synchronized(lock){
        if(closed)return@synchronized
        revision++;request=null;paused=false;snapshot=Snapshot(revision);lock.notifyAll()
    }}
    fun close(){synchronized(lock){
        if(closed)return@synchronized
        closed=true;revision++;request=null;snapshot=Snapshot(revision,State.CLOSED);lock.notifyAll()
    }}
}
