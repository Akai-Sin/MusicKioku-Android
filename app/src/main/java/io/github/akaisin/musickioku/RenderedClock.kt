package io.github.akaisin.musickioku

/** Translate desktop Tempo's block-end song timestamps to the device's
 * played-frame clock. Bounded, monotonic, and confined to the output worker.
 * The timestamps are approximate at block boundaries, not DAC timestamps. */
internal class RenderedClock(atMs:Long, private val delayFrames:Int) {
    private data class Point(val frame:Long,val ms:Long)
    private val points=java.util.ArrayDeque<Point>()
    private var rendered=0L
    private var lastMs=atMs.coerceAtLeast(0)
    private var lastHeard=0L
    init {
        require(delayFrames>=0)
        points.add(Point(0,lastMs))
        if(delayFrames>0)points.add(Point(delayFrames.toLong(),lastMs))
    }
    fun record(frames:Int,songMs:Long):Boolean {
        if(frames<=0||songMs<0||points.size>=512)return false
        rendered+=frames
        lastMs=maxOf(lastMs,songMs)
        points.add(Point(rendered+delayFrames,lastMs))
        return true
    }
    fun heard(frames:Long):Long {
        val f=frames.coerceIn(lastHeard,rendered)
        lastHeard=f
        while(points.size>1){
            val it=points.iterator();it.next()
            if(it.next().frame>f)break
            points.removeFirst()
        }
        val a=points.first
        if(points.size==1)return a.ms
        val it=points.iterator();it.next();val b=it.next()
        if(f<=a.frame)return a.ms
        return a.ms+((b.ms-a.ms).toDouble()*(f-a.frame)/(b.frame-a.frame)).toLong()
    }
}
