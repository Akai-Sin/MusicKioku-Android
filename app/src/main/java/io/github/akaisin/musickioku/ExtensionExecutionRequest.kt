package io.github.akaisin.musickioku

import java.util.UUID

/** Prepared, host-only request. No execution or transport authority.
 * Script bytes are copied to prevent accidental mutation and the digest
 * binds the exact entry script independently of its containing ZIP.
 */
internal class ExtensionExecutionRequest private constructor(
    val session:ExtensionWorkerProtocol.Session,
    val extensionId:String,
    val archiveSha256:String,
    val hook:String,
    val scriptSha256:String,
    private val script:ByteArray,
){
    val scriptSize:Int get()=script.size
    fun scriptSnapshot():ByteArray=script.copyOf()

    // Before any future dispatch or accepting results, re-check the current
    // archive and consent. A prepared request does not survive revocation.
    fun stillApproved(archives:ExtensionArchiveStore,entry:ExtensionArchiveStore.Entry,
        approved:(ExtensionArchiveStore.Entry)->Boolean):Boolean=runCatching{
        if(extensionId!=entry.id||archiveSha256!=entry.sha256||!approved(entry))return false
        val current=archives.verifiedSnapshot(entry)
        val verified=entry.copy(preview=current.preview)
        ExtensionCapabilityPolicy.key(verified,hook)!=null&&approved(verified)&&
            ExtensionPackage.digest(ExtensionPackage.entryScript(current))==scriptSha256
    }.getOrDefault(false)

    companion object{
        // Conservative Binder payload ceiling, well below shared transaction
        // buffer. Larger scripts need a separately reviewed FD transport.
        const val MAX_IPC_SCRIPT=256*1024
        fun prepare(archives:ExtensionArchiveStore,entry:ExtensionArchiveStore.Entry,
            approved:(ExtensionArchiveStore.Entry)->Boolean):ExtensionExecutionRequest{
            val hook=ExtensionCapabilityPolicy.AUDIO_SOURCE
            require(ExtensionCapabilityPolicy.key(entry,hook)!=null&&approved(entry)){"Capability not approved."}
            val current=archives.verifiedSnapshot(entry)
            val verified=entry.copy(preview=current.preview)
            require(ExtensionCapabilityPolicy.key(verified,hook)!=null&&approved(verified)){"Capability revoked."}
            val script=ExtensionPackage.entryScript(current)
            require(script.size in 1..MAX_IPC_SCRIPT){"Entry script exceeds IPC limit."}
            require(approved(verified)){"Capability revoked."}
            return ExtensionExecutionRequest(
                ExtensionWorkerProtocol.Session(UUID.randomUUID().toString().replace("-","")),
                verified.id,verified.sha256,hook,ExtensionPackage.digest(script),script.copyOf())
        }
    }
}
