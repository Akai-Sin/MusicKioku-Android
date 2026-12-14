package io.github.akaisin.musickioku

import android.content.Context

/** Private consent records; diagnostics use process-local invalidation leases.
 * Always revalidate archive integrity before granting. */
internal class ExtensionCapabilityStore(context:Context,private val archives:ExtensionArchiveStore){
    private val prefs=context.applicationContext.getSharedPreferences("extension-capabilities",Context.MODE_PRIVATE)

    fun approved(entry:ExtensionArchiveStore.Entry):Boolean=
        ExtensionCapabilityPolicy.approved(entry,ExtensionCapabilityPolicy.AUDIO_SOURCE){
            runCatching{prefs.getBoolean(it,false)}.getOrDefault(false)
        }

    private fun storageKey(entry:ExtensionArchiveStore.Entry):String?=
        ExtensionCapabilityPolicy.key(entry,ExtensionCapabilityPolicy.AUDIO_SOURCE)?.let{"$it:storage"}

    fun storageApproved(entry:ExtensionArchiveStore.Entry):Boolean=
        approved(entry)&&storageKey(entry)?.let{key->
            runCatching{prefs.getBoolean(key,false)}.getOrDefault(false)
        }==true

    fun approveStorage(entry:ExtensionArchiveStore.Entry){
        archives.verifiedSnapshot(entry)
        val key=storageKey(entry)?:error("Storage unavailable.")
        epochs.invalidate(entry.id){
            check(approved(entry)){"Audio source capability not approved."}
            check(prefs.edit().putBoolean(key,true).commit()){"Could not approve storage."}
        }
    }

    fun revokeStorage(entry:ExtensionArchiveStore.Entry){
        val key=storageKey(entry)?:error("Storage unavailable.")
        epochs.invalidate(entry.id){
            check(prefs.edit().remove(key).commit()){"Could not revoke storage."}
        }
    }

    /** Host-owned approval records only; no DNS, HTTP or worker authority. */
    fun httpHosts(entry:ExtensionArchiveStore.Entry):List<String> =
        ExtensionHttpPolicy.approvedHosts(entry,prefs.all)

    fun approveHttpHost(entry:ExtensionArchiveStore.Entry,host:String){
        val key=ExtensionHttpPolicy.consentKey(entry,host)?:error("Invalid HTTPS scope.")
        epochs.invalidate(entry.id){
            archives.verifiedSnapshot(entry)
            check(ExtensionHttpPolicy.canGrant(entry,host,prefs.all)){"HTTPS approval denied or host limit reached."}
            check(prefs.edit().putBoolean(key,true).commit()){"Could not approve HTTPS scope."}
        }
    }

    fun revokeHttpHost(entry:ExtensionArchiveStore.Entry,host:String){
        val key=ExtensionHttpPolicy.consentKey(entry,host)?:error("Invalid HTTPS scope.")
        epochs.invalidate(entry.id){
            check(prefs.edit().remove(key).commit()){"Could not revoke HTTPS scope."}
        }
    }

    /** For the future broker's short admission/result decisions only.
     * Never hold this lock while resolving DNS or doing network I/O.
     * Host is checked against persisted consent, not inferred as approved
     * from a requested URL. Use the original invocation lease. */
    fun <T> withHttpApproval(entry:ExtensionArchiveStore.Entry,lease:ExtensionConsentEpoch.Lease,
        host:String,action:()->T):T?{
        if(entry.id!=lease.id)return null
        return epochs.ifCurrent(lease,{ExtensionHttpPolicy.approved(entry,host,prefs.all)}){
            archives.verifiedSnapshot(entry)
            action()
        }
    }

    /** Host-owned access. Never pass the namespace or file path to JavaScript.
     * Capture a lease before verifying the archive and check again on access. */
    fun <T> withStorage(entry:ExtensionArchiveStore.Entry,action:(ExtensionPrivateStorage.Namespace)->T):T?{
        val lease=epochs.lease(entry.id){storageApproved(entry)}?:return null
        archives.verifiedSnapshot(entry)
        return epochs.ifCurrent(lease,{storageApproved(entry)}){
            action(ExtensionPrivateStorage.Namespace.of(entry.id,entry.sha256))
        }
    }

    /** Use the original audio consent lease; storage changes also invalidate it. */
    fun <T> withStorage(entry:ExtensionArchiveStore.Entry,lease:ExtensionConsentEpoch.Lease,
        action:(ExtensionPrivateStorage.Namespace)->T):T?{
        if(entry.id!=lease.id)return null
        archives.verifiedSnapshot(entry)
        return epochs.ifCurrent(lease,{storageApproved(entry)}){
            action(ExtensionPrivateStorage.Namespace.of(entry.id,entry.sha256))
        }
    }

    /** Invalidate any diagnostic lease before a host-side settings change. */
    fun <T> changeSettings(entry:ExtensionArchiveStore.Entry,action:()->T):T{
        var result:Result<T>?=null
        epochs.invalidate(entry.id){result=runCatching(action)}
        return checkNotNull(result).getOrThrow()
    }

    /** Prepare verified bytes for review or explicit isolated registration check. */
    fun prepareRequest(entry:ExtensionArchiveStore.Entry):ExtensionExecutionRequest=
        ExtensionExecutionRequest.prepare(archives,entry,::approved)

    fun lease(entry:ExtensionArchiveStore.Entry):ExtensionConsentEpoch.Lease?=
        epochs.lease(entry.id){approved(entry)}

    fun <T> ifCurrent(entry:ExtensionArchiveStore.Entry,lease:ExtensionConsentEpoch.Lease,action:()->T):T?{
        if(entry.id!=lease.id)return null
        return epochs.ifCurrent(lease,{approved(entry)},action)
    }

    fun approve(entry:ExtensionArchiveStore.Entry){
        val verified=archives.list().singleOrNull{
            it.fileName==entry.fileName&&it.id==entry.id&&it.sha256==entry.sha256
        }?:error("Extension is unavailable.")
        val key=ExtensionCapabilityPolicy.key(verified,ExtensionCapabilityPolicy.AUDIO_SOURCE)
            ?:error("No supported declared hook.")
        epochs.invalidate(entry.id){
            check(prefs.edit().putBoolean(key,true).commit()){"Could not save approval."}
        }
    }

    /** Revoke by identity even when the archive has failed its integrity check. */
    fun revoke(id:String)=epochs.invalidate(id){
        val prefix="capability:$id:"
        val edit=prefs.edit()
        prefs.all.keys.filter{it.startsWith(prefix)}.forEach{edit.remove(it)}
        check(edit.commit()){"Could not revoke approval."}
    }

    companion object{
        private val epochs=ExtensionConsentEpoch()
    }
}
