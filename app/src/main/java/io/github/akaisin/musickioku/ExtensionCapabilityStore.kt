package io.github.akaisin.musickioku

import android.content.Context

/** Private consent records only. The runtime deliberately does not consume
 * these records yet. Always revalidate archive integrity before granting. */
internal class ExtensionCapabilityStore(context:Context,private val archives:ExtensionArchiveStore){
    private val prefs=context.applicationContext.getSharedPreferences("extension-capabilities",Context.MODE_PRIVATE)

    fun approved(entry:ExtensionArchiveStore.Entry):Boolean=
        ExtensionCapabilityPolicy.approved(entry,ExtensionCapabilityPolicy.AUDIO_SOURCE){
            runCatching{prefs.getBoolean(it,false)}.getOrDefault(false)
        }

    /** Prepare verified bytes for review or explicit isolated registration check. */
    fun prepareRequest(entry:ExtensionArchiveStore.Entry):ExtensionExecutionRequest=
        ExtensionExecutionRequest.prepare(archives,entry,::approved)

    fun approve(entry:ExtensionArchiveStore.Entry){
        val verified=archives.list().singleOrNull{
            it.fileName==entry.fileName&&it.id==entry.id&&it.sha256==entry.sha256
        }?:error("Extension is unavailable.")
        val key=ExtensionCapabilityPolicy.key(verified,ExtensionCapabilityPolicy.AUDIO_SOURCE)
            ?:error("No supported declared hook.")
        check(prefs.edit().putBoolean(key,true).commit()){"Could not save approval."}
    }

    /** Revoke by identity even when the archive has failed its integrity check. */
    fun revoke(id:String){
        val prefix="capability:$id:"
        val edit=prefs.edit()
        prefs.all.keys.filter{it.startsWith(prefix)}.forEach{edit.remove(it)}
        check(edit.commit()){"Could not revoke approval."}
    }
}
