package io.github.akaisin.musickioku

/** Main-looper guard for asynchronous decoder probes. A stale result must not
 * change backend after playback, queue, or output settings have changed. */
internal class BackendProbeGate<K:Any>{
    data class Ticket<K>(val key:K,val serial:Long)
    private var serial=0L
    private var pending:Ticket<K>?=null
    private var attempted:K?=null
    fun begin(key:K):Ticket<K>?{
        if(attempted==key)return null
        attempted=key
        return Ticket(key,++serial).also{pending=it}
    }
    fun accept(ticket:Ticket<K>,current:K?):Boolean{
        if(pending!=ticket)return false
        pending=null
        return ticket.key==current
    }
    fun reset(){pending=null;attempted=null;serial++}
}
