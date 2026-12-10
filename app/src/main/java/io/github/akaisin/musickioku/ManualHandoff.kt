package io.github.akaisin.musickioku

/** Explicit selection, scoped to one playback session. Latest pending target wins. */
internal class ManualMailbox<T>{
    data class Request<T>(val playbackId:Long,val uid:Long,val source:T,val atMs:Long,val fade:ManualFade)
    private var pending:Request<T>?=null
    @Synchronized fun offer(request:Request<T>){pending=request}
    @Synchronized fun take(playbackId:Long):Request<T>?{
        val r=pending?:return null
        if(r.playbackId!=playbackId)return null
        pending=null;return r
    }
    @Synchronized fun clear(){pending=null}
}
internal data class ManualFade(val ms:Int=0,val auto:Boolean=false,val hold:Boolean=false)
internal object ManualFadePlanner{
    fun plan(base:Int,auto:Boolean,duration:Long,position:Long,speed:Float,silence:Long=0,naturalFade:Long=0):ManualFade{
        if(base !in 1..12000||!speed.isFinite()||speed !in .5f..2f)return ManualFade()
        val end=(duration-silence.coerceIn(0,31000)).coerceAtLeast(0)
        val remaining=(end-position).coerceAtLeast(0)
        val left=if(duration>0)(remaining/speed.toDouble()).toLong()else Long.MAX_VALUE
        val ms=minOf(base.toLong(),left).coerceAtLeast(40).toInt()
        return ManualFade(ms,auto,duration>0&&naturalFade.coerceIn(0,31000)*2>=remaining&&left<=base)
    }
}
