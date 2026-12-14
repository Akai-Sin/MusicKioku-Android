package io.github.akaisin.musickioku

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.io.File
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

internal interface ExtensionSecretKeys{
    fun existing(alias:String):SecretKey?
    fun create(alias:String):SecretKey
    fun delete(alias:String)
}
internal object AndroidExtensionSecretKeys:ExtensionSecretKeys{
    private fun store()=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
    override fun existing(alias:String):SecretKey?{
        val key=store().getKey(alias,null)?:return null
        return key as? SecretKey?:error("Invalid extension key.")
    }
    override fun create(alias:String):SecretKey{
        check(!store().containsAlias(alias))
        val generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore")
        generator.init(KeyGenParameterSpec.Builder(alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setRandomizedEncryptionRequired(true).build())
        return generator.generateKey()
    }
    override fun delete(alias:String){store().deleteEntry(alias)}
}

/** Host-only write/delete/status vault. No worker or ordinary settings read.
 * Existing ciphertext is not silently rekeyed if the key is lost. */
internal class ExtensionSecretVault(root:File,private val archives:ExtensionArchiveStore,
    private val keys:ExtensionSecretKeys=AndroidExtensionSecretKeys){
    private val records=ExtensionPrivateStorage(root)
    private fun namespace(entry:ExtensionArchiveStore.Entry)=
        ExtensionPrivateStorage.Namespace.of(entry.id,entry.sha256)
    private fun declared(entry:ExtensionArchiveStore.Entry,field:String){
        val defs=ExtensionPackage.settings(archives.verifiedSnapshot(entry))
        require(defs.any{it.key==field&&it.kind=="secret"}){"Unknown secret field."}
    }
    fun has(entry:ExtensionArchiveStore.Entry,field:String):Boolean=synchronized(lock){
        declared(entry,field)
        field in records.keys(namespace(entry))
    }
    fun save(entry:ExtensionArchiveStore.Entry,field:String,value:String)=synchronized(lock){
        declared(entry,field)
        require(ExtensionSecretCrypto.valid(value))
        val ns=namespace(entry)
        val alias=ExtensionSecretCrypto.alias(ns)
        val existing=keys.existing(alias)
        val key=existing?:run{
            check(records.keys(ns).isEmpty()){"Secret key unavailable; clear secrets first."}
            keys.create(alias)
        }
        val ciphertext=ExtensionSecretCrypto.seal(key,ns,field,value)
        records.set(ns,field,JSONObject.quote(ciphertext))
    }
    fun remove(entry:ExtensionArchiveStore.Entry,field:String)=synchronized(lock){
        declared(entry,field)
        val ns=namespace(entry)
        records.remove(ns,field)
        if(records.keys(ns).isEmpty()){
            keys.delete(ExtensionSecretCrypto.alias(ns))
            records.clear(ns)
        }
    }
    /** Cleanup works even when archive integrity verification fails. */
    fun clear(entry:ExtensionArchiveStore.Entry)=synchronized(lock){
        val ns=namespace(entry)
        require(entry.fileName==entry.id+"."+entry.sha256+".zip")
        keys.delete(ExtensionSecretCrypto.alias(ns))
        records.clear(ns)
    }
    companion object{private val lock=Any()}
}
