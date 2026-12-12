package io.github.akaisin.musickioku

/** Confined to the isolated service main looper. Keep cancelled jobs reserved
 * until native evaluation has actually returned. */
internal class ExtensionWorkerOwner {
    data class Job(val uid:Int,val nonce:String,val token:Long)
    private var active:Job?=null
    private var cancelled=false
    fun begin(job:Job):Boolean {
        if(active!=null||job.uid<=0||job.token<=0||
            !ExtensionWorkerProtocol.valid(ExtensionWorkerProtocol.VERSION,job.nonce))return false
        active=job;cancelled=false
        return true
    }
    fun cancel(uid:Int,nonce:String?):Long? {
        val job=active?:return null
        if(job.uid!=uid||job.nonce!=nonce)return null
        cancelled=true
        return job.token
    }
    fun cancelActive():Long? {
        val job=active?:return null
        return cancel(job.uid,job.nonce)
    }
    /** True only for the live, non-cancelled owner. */
    fun finish(job:Job):Boolean {
        if(active!=job)return false
        val deliver=!cancelled
        active=null;cancelled=false
        return deliver
    }
    fun busy():Boolean=active!=null
}
