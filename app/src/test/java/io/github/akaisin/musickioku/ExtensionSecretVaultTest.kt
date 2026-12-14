package io.github.akaisin.musickioku

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class ExtensionSecretVaultTest{
    @get:Rule val temp=TemporaryFolder()
    private class Keys:ExtensionSecretKeys{
        val map=mutableMapOf<String,SecretKey>()
        override fun existing(alias:String)=map[alias]
        override fun create(alias:String):SecretKey{
            check(alias !in map)
            return KeyGenerator.getInstance("AES").apply{init(256)}.generateKey().also{map[alias]=it}
        }
        override fun delete(alias:String){map.remove(alias)}
    }
    private fun install(archives:ExtensionArchiveStore,id:String="audio.example"):ExtensionArchiveStore.Entry{
        val bytes=ByteArrayOutputStream()
        ZipOutputStream(bytes).use{zip->
            val manifest="""{"id":"$id","name":"Example","settings":[{"key":"token","type":"secret","label":"Token"},{"key":"other","type":"secret","label":"Other"},{"key":"name","type":"text","label":"Name"}]}"""
            for((name,value) in listOf("manifest.json" to manifest,"main.js" to "42")){
                zip.putNextEntry(ZipEntry(name));zip.write(value.toByteArray());zip.closeEntry()
            }
        }
        return archives.install(ExtensionPackage.prepare(ByteArrayInputStream(bytes.toByteArray())))
    }
    @Test fun authenticatedEnvelopeIsBoundToFieldAndPackage(){
        val ns=ExtensionPrivateStorage.Namespace.of("audio.example","a".repeat(64))
        val other=ExtensionPrivateStorage.Namespace.of(ns.id,"b".repeat(64))
        val key=Keys().create("test")
        val first=ExtensionSecretCrypto.seal(key,ns,"token","test-secret")
        val second=ExtensionSecretCrypto.seal(key,ns,"token","test-secret")
        assertNotEquals(first,second)
        assertEquals("test-secret",ExtensionSecretCrypto.open(key,ns,"token",first))
        assertTrue(runCatching{ExtensionSecretCrypto.open(key,ns,"other",first)}.isFailure)
        assertTrue(runCatching{ExtensionSecretCrypto.open(key,other,"token",first)}.isFailure)
        val bytes=java.util.Base64.getDecoder().decode(first)
        bytes[bytes.lastIndex]=(bytes.last().toInt() xor 1).toByte()
        assertTrue(runCatching{ExtensionSecretCrypto.open(key,ns,"token",java.util.Base64.getEncoder().encodeToString(bytes))}.isFailure)
        assertFalse(ExtensionSecretCrypto.valid("x".repeat(4097)))
        assertFalse(ExtensionSecretCrypto.valid("é".repeat(2049)))
    }
    @Test fun recordsAreEncryptedAndOnlyDeclaredSecretsAccepted(){
        val archives=ExtensionArchiveStore(temp.newFolder())
        val entry=install(archives)
        val root=temp.newFolder()
        val keys=Keys()
        val vault=ExtensionSecretVault(root,archives,keys)
        vault.save(entry,"token","private-test-value")
        assertTrue(vault.has(entry,"token"))
        val ns=ExtensionPrivateStorage.Namespace.of(entry.id,entry.sha256)
        assertFalse(File(root,ns.fileName).readText().contains("private-test-value"))
        assertTrue(runCatching{vault.save(entry,"name","not-secret")}.isFailure)
        assertTrue(runCatching{vault.save(entry,"missing","not-secret")}.isFailure)
        assertFalse(org.json.JSONObject(ExtensionSettings(temp.newFolder(),archives).diagnosticSnapshot(entry)).has("token"))
        vault.save(entry,"other","second")
        vault.remove(entry,"token")
        assertFalse(vault.has(entry,"token"))
        assertTrue(vault.has(entry,"other"))
        assertTrue(keys.map.isNotEmpty())
        vault.remove(entry,"other")
        assertTrue(keys.map.isEmpty())
    }
    @Test fun lostKeyFailsClosedAndClearWorksWithoutArchive(){
        val archives=ExtensionArchiveStore(temp.newFolder())
        val entry=install(archives)
        val other=install(archives,"audio.other")
        val keys=Keys()
        val root=temp.newFolder()
        val vault=ExtensionSecretVault(root,archives,keys)
        vault.save(entry,"token","one")
        vault.save(other,"token","two")
        keys.delete(ExtensionSecretCrypto.alias(ExtensionPrivateStorage.Namespace.of(entry.id,entry.sha256)))
        assertTrue(runCatching{vault.save(entry,"token","replacement")}.isFailure)
        archives.remove(entry.fileName)
        assertTrue(runCatching{vault.save(entry,"token","replacement")}.isFailure)
        vault.clear(entry)
        assertTrue(vault.has(other,"token"))
        assertEquals(1,keys.map.size)
    }
}
