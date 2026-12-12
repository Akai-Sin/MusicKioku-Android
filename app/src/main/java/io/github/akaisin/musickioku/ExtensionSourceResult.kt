package io.github.akaisin.musickioku

import org.json.JSONObject
import java.net.URI
import java.util.Locale

/**
 * Conservative Android subset of desktop ResolvedExtStream.
 * A structurally valid result is not a grant to fetch or play the URL.
 * No headers, credentials, MPD bodies, redirects, or network calls here.
 */
internal object ExtensionSourceResult {
    const val MAX_RESULT_BYTES=64*1024
    data class Candidate(
        val extensionId:String,val archiveSha256:String,val provider:String,
        val url:String,val codec:String,val mime:String,val lossless:Boolean,
        val bitDepth:Int?,val sampleRate:Int?,val bitrateKbps:Int?,
        val durationMs:Long?,val expiresInMs:Long?
    )
    private val allowed=setOf("provider","url","codec","lossless","bit_depth",
        "sample_rate","bitrate_kbps","duration_ms","expires_in_ms")
    private val idPattern=Regex("[a-z0-9_][a-z0-9_.-]{0,127}")
    private val digestPattern=Regex("[0-9a-f]{64}")
    private val dnsLabel=Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
    private val blockedSuffixes=setOf("localhost","local","internal","lan","home","test","invalid","onion")
    private fun text(obj:JSONObject,key:String,max:Int):String {
        val v=obj.opt(key) as? String?:error("Missing or invalid $key")
        require(v.length in 1..max&&v==v.trim()&&v.none{it.isISOControl()})
        return v
    }
    private fun number(obj:JSONObject,key:String,min:Long,max:Long):Long?{
        if(!obj.has(key)||obj.isNull(key))return null
        val value=obj.opt(key)
        val n=when(value){
            is Int->value.toLong()
            is Long->value
            else->error("Non-integer $key")
        }
        require(n in min..max)
        return n
    }
    private fun safeHttps(url:String,mime:String):Boolean {
        if(!ProviderSourceResolver.eligible(url,mime))return false
        val uri=URI(url)
        if(uri.scheme!="https"||uri.port !in listOf(-1,443))return false
        val host=uri.host?.lowercase(Locale.ROOT)?:return false
        val labels=host.split('.')
        // Reject literal IPs, unqualified names, trailing dots, reserved/local
        // suffixes, IDN aliases, and ambiguous authority forms. This is not
        // DNS/IP validation; a network broker must independently enforce that.
        if(labels.size<2||labels.any{!dnsLabel.matches(it)||it.startsWith("xn--")})return false
        if(labels.last().none{it in 'a'..'z'}||labels.last() in blockedSuffixes)return false
        if(uri.rawAuthority?.lowercase(Locale.ROOT) !in setOf(host,"$host:443"))return false
        return true
    }
    /** Only flat scalar objects are allowed: reject nested structures before
     * the platform JSON parser sees them, even for malicious hook results. */
    private fun flatObject(json:String):Boolean{
        val s=json.trim()
        if(s.length<2||s.first()!='{'||s.last()!='}')return false
        var quoted=false
        var escaped=false
        for(i in 1 until s.lastIndex){
            val c=s[i]
            if(quoted){
                if(escaped)escaped=false
                else if(c=='\\')escaped=true
                else if(c=='"')quoted=false
                else if(c<' ')return false
            }else{
                if(c=='"')quoted=true
                else if(c in "{}[]"||c=='\u0000')return false
            }
        }
        return !quoted&&!escaped
    }
    /** The diagnostic never exposes a URL, even when the candidate is valid. */
    fun diagnosticAccepted(bytes:ByteArray,extensionId:String,archiveSha256:String):Boolean=runCatching{
        require(bytes.size in 1..MAX_RESULT_BYTES)
        require(idPattern.matches(extensionId)&&!extensionId.contains("..")&&digestPattern.matches(archiveSha256))
        val value=Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        value=="no-result"||parse(value,extensionId,archiveSha256)!=null
    }.getOrDefault(false)

    fun parse(json:String,extensionId:String,archiveSha256:String):Candidate?=runCatching{
        require(idPattern.matches(extensionId)&&!extensionId.contains("..")&&digestPattern.matches(archiveSha256))
        require(json.length in 1..MAX_RESULT_BYTES&&json.toByteArray(Charsets.UTF_8).size<=MAX_RESULT_BYTES)
        require(flatObject(json))
        // The worker serializes an object; require exactly one JSON object.
        val tokener=org.json.JSONTokener(json)
        val obj=tokener.nextValue() as? JSONObject?:error("Expected source object")
        require(tokener.nextClean()=='\u0000')
        require(obj.keys().asSequence().all{it in allowed})
        val provider=text(obj,"provider",128)
        val url=text(obj,"url",8192)
        val codec=text(obj,"codec",32).lowercase(Locale.ROOT)
        val mime=when(codec){
            "flac"->"audio/flac"
            "opus"->"audio/opus"
            else->error("Unsupported direct codec")
        }
        val lossless=obj.opt("lossless") as? Boolean?:error("Missing lossless flag")
        require(lossless==(codec=="flac")&&safeHttps(url,mime))
        val bitDepth=number(obj,"bit_depth",4,32)?.toInt()
        val sampleRate=number(obj,"sample_rate",8000,192000)?.toInt()
        val bitrate=number(obj,"bitrate_kbps",1,50000)?.toInt()
        val duration=number(obj,"duration_ms",1,43200000)
        val expiry=number(obj,"expires_in_ms",1,86400000)
        Candidate(extensionId,archiveSha256,provider,url,codec,mime,lossless,
            bitDepth,sampleRate,bitrate,duration,expiry)
    }.getOrNull()

    /** Do not automatically trust a new URL merely because it is well formed.
     * Only match the exact user-confirmed binding in the current library.
     * A future playback broker must still validate DNS, redirects and bytes.
     */
    fun <T> matchConfirmed(candidate:Candidate,confirmedUri:String?,library:List<T>,
        uri:(T)->String,mime:(T)->String?):T? {
        if(confirmedUri!=candidate.url)return null
        val found=ProviderSourceResolver.resolve(confirmedUri,library,uri,mime)?:return null
        val declared=mime(found)?.lowercase(Locale.ROOT)
        return found.takeIf{declared==candidate.mime||(candidate.codec=="flac"&&declared=="audio/x-flac")}
    }
}
