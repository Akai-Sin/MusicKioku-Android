package io.github.akaisin.musickioku

import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Authenticated envelope bound to exact package and declared field. */
internal object ExtensionSecretCrypto {
    const val MAX_SECRET_BYTES=4096
    private const val IV_BYTES=12
    private const val TAG_BYTES=16
    private const val VERSION=1
    private const val MAX_ENVELOPE=1+IV_BYTES+MAX_SECRET_BYTES+TAG_BYTES
    private val fieldPattern=Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}")
    private fun identity(ns:ExtensionPrivateStorage.Namespace)=
        "musickioku.extension.secret.v1:"+ns.id+":"+ns.digest
    fun alias(ns:ExtensionPrivateStorage.Namespace):String=
        "musickioku.extension.secret."+MessageDigest.getInstance("SHA-256")
            .digest(identity(ns).toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(java.util.Locale.ROOT,it.toInt() and 255)}
    private fun aad(ns:ExtensionPrivateStorage.Namespace,field:String):ByteArray{
        require(fieldPattern.matches(field))
        return (identity(ns)+":"+field).toByteArray(Charsets.UTF_8)
    }
    fun valid(value:String):Boolean=value.length in 1..MAX_SECRET_BYTES&&
        value.none{it.isISOControl()}&&Charsets.UTF_8.newEncoder().canEncode(value)&&
        value.toByteArray(Charsets.UTF_8).size<=MAX_SECRET_BYTES

    fun seal(key:SecretKey,ns:ExtensionPrivateStorage.Namespace,field:String,value:String):String{
        require(valid(value)){"Invalid secret value."}
        val plain=value.toByteArray(Charsets.UTF_8)
        try{
            val cipher=Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE,key)
            val iv=cipher.iv
            require(iv.size==IV_BYTES)
            cipher.updateAAD(aad(ns,field))
            val encrypted=cipher.doFinal(plain)
            require(encrypted.size==plain.size+TAG_BYTES)
            val envelope=ByteBuffer.allocate(1+iv.size+encrypted.size)
                .put(VERSION.toByte()).put(iv).put(encrypted).array()
            return Base64.getEncoder().encodeToString(envelope)
        }finally{plain.fill(0)}
    }

    /** Internal primitive for authenticated reads; no current UI/worker caller. */
    internal fun open(key:SecretKey,ns:ExtensionPrivateStorage.Namespace,field:String,encoded:String):String{
        require(encoded.length in 1..((MAX_ENVELOPE+2)/3*4))
        val envelope=Base64.getDecoder().decode(encoded)
        require(envelope.size in (1+IV_BYTES+TAG_BYTES+1)..MAX_ENVELOPE&&envelope[0].toInt()==VERSION)
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key,GCMParameterSpec(TAG_BYTES*8,envelope,1,IV_BYTES))
        cipher.updateAAD(aad(ns,field))
        val plain=cipher.doFinal(envelope,1+IV_BYTES,envelope.size-1-IV_BYTES)
        return try{
            val value=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(plain)).toString()
            require(valid(value))
            value
        }finally{plain.fill(0)}
    }
}
