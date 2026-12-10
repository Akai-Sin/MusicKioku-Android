package io.github.akaisin.musickioku

/** Retry only an invalidated or stalled output, never an unsupported decoder.
 * A consecutive track gets one attempt; successful resume does not re-arm it. */
internal class OutputRecovery {
    enum class Cause { DEVICE_LOST, STALLED, OTHER }
    private var attemptedUid:Long?=null
    fun reset(){attemptedUid=null}
    fun tryRetry(uid:Long,position:Long,duration:Long,cause:Cause):Boolean{
        if(uid<=0||duration<=0||position !in 0 until duration||cause==Cause.OTHER||attemptedUid==uid)return false
        attemptedUid=uid;return true
    }
    companion object{
        fun removed(routeId:Int?,removedIds:IntArray):Boolean=routeId!=null&&routeId>0&&routeId in removedIds
    }
}
