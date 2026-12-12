package io.github.akaisin.musickioku

/** Process-local invalidation of outstanding diagnostic leases.
 * Revocation invalidates old leases even after the same digest is reapproved.
 * The lock also serializes the short dispatch/result acceptance decision. */
internal class ExtensionConsentEpoch {
    data class Lease internal constructor(val id:String,val generation:Long)
    private val generations=HashMap<String,Long>()
    @Synchronized fun lease(id:String,approved:()->Boolean):Lease?=
        if(approved())Lease(id,generations[id]?:0L) else null

    @Synchronized fun <T> ifCurrent(lease:Lease,approved:()->Boolean,action:()->T):T?=
        if((generations[lease.id]?:0L)==lease.generation&&approved())action() else null

    @Synchronized fun invalidate(id:String,change:()->Unit){
        generations[id]=Math.addExact(generations[id]?:0L,1L)
        change()
    }
}
