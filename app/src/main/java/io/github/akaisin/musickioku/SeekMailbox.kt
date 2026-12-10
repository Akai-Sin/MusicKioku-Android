package io.github.akaisin.musickioku

/** A seek is scoped to the request and the heard track, never a queued decoder. */
internal class SeekMailbox<T>{
    data class Request<T>(val playbackId:Long,val uid:Long,val generation:Long,val source:T,val atMs:Long)
    private var pending:Request<T>?=null
    @Synchronized fun offer(request:Request<T>){pending=request}
    @Synchronized fun take(playbackId:Long):Request<T>?{
        val r=pending?:return null
        if(r.playbackId!=playbackId)return null
        pending=null;return r
    }
    @Synchronized fun clear(){pending=null}
}
