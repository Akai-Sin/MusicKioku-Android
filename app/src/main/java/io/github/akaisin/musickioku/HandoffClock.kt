package io.github.akaisin.musickioku

/** Tracks the one rendered-ahead song until its first frame reaches the sink. */
internal class HandoffClock(uid:Long,atMs:Long,duration:Long,private val delayFrames:Int,initialGeneration:Long=1){
    data class Heard(val generation:Long,val uid:Long,val positionMs:Long,val durationMs:Long)
    private data class Segment(val generation:Long,val uid:Long,val duration:Long,val origin:Long,val clock:RenderedClock)
    private var current=Segment(initialGeneration,uid,duration,0,RenderedClock(atMs,delayFrames))
    private var pending:Segment?=null
    private var rendered=0L
    private var played=0L
    fun begin(generation:Long,uid:Long,duration:Long,frame:Long,atMs:Long):Boolean{
        if(pending!=null||generation!=current.generation+1||frame!=rendered||duration<=0||atMs<0||atMs>=duration)return false
        pending=Segment(generation,uid,duration,frame,RenderedClock(atMs,delayFrames));return true
    }
    fun record(frames:Int,ms:Long):Boolean{
        val s=pending?:current
        if(!s.clock.record(frames,ms))return false
        rendered+=frames;return true
    }
    fun heard(frames:Long):Heard{
        played=frames.coerceIn(played,rendered)
        val p=pending
        if(p!=null&&played>=p.origin+delayFrames){current=p;pending=null}
        return Heard(current.generation,current.uid,current.clock.heard(played-current.origin).coerceAtMost(current.duration),current.duration)
    }
}
