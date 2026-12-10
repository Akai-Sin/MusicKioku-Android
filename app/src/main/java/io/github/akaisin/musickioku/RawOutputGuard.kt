package io.github.akaisin.musickioku

import java.util.concurrent.atomic.AtomicBoolean

/** Both native sink implementations must hold the same process-wide lease. */
internal object NativeOutputLease {
    private val occupied=AtomicBoolean(false)
    fun acquire():Boolean=occupied.compareAndSet(false,true)
    fun release(){occupied.set(false)}
}

/** Route IDs are session-only. Never write to a different or unknown route. */
internal object RawOutputGuard {
    fun eligible(selected:Int?,connected:List<Int>,anticipated:List<Int>):Boolean =
        selected!=null&&selected>0&&selected in connected&&anticipated.distinct().singleOrNull()==selected
    fun mayWrite(selected:Int,actual:Int?,profileOwned:Boolean,eligible:Boolean):Boolean =
        selected>0&&actual==selected&&profileOwned&&eligible
    fun playedPosition(atMs:Long,frames:Long,rate:Int,durationMs:Long):Long {
        require(rate in 8000..192000&&atMs>=0&&durationMs>=atMs)
        val remaining=durationMs-atMs
        val f=frames.coerceAtLeast(0)
        // Bound before multiplication; a valid native duration is <= 12 hours.
        val elapsed=if(f/ rate>=remaining/1000+1)remaining else
            (f/rate*1000+(f%rate)*1000/rate).coerceAtMost(remaining)
        return atMs+elapsed
    }
}
