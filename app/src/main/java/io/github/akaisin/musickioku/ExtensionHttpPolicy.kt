package io.github.akaisin.musickioku

import java.net.URI
import java.util.Locale

/** Offline policy only. A validated request is NOT a network authorization.
 * The future broker must verify original consent, resolve once, validate all
 * answers and pin the actual connection to an approved address with TLS
 * hostname verification. No proxies, redirects, ambient credentials or DNS here.
 */
internal object ExtensionHttpPolicy {
    const val MAX_URL=8192
    const val MAX_HEADERS=8
    const val MAX_HEADER_BYTES=2048
    const val MAX_RESPONSE_BYTES=256*1024
    const val MAX_REQUESTS=4
    const val MAX_APPROVED_HOSTS=8
    const val DEFAULT_TIMEOUT_MS=1000L
    const val MAX_TIMEOUT_MS=2000L

    private val label=Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")
    private val tld=Regex("[a-z]{2,63}")
    private val blockedSuffixes=setOf("localhost","local","internal","lan","home","test",
        "invalid","onion","example","arpa","corp","alt")
    private val blockedDomains=setOf("youtube.com","youtu.be","youtube-nocookie.com",
        "googlevideo.com","spotify.com","scdn.co")
    private val allowedHeaders=setOf("accept","accept-language")
    private fun blocked(host:String)=blockedDomains.any{host==it||host.endsWith("."+it)}

    /** DNS name only, no wildcard, IP literals, IDN aliases or trailing dot. */
    fun canonicalHost(value:String):String?{
        if(value.length !in 1..253||value.any{it.code !in 33..126})return null
        val host=value.lowercase(Locale.ROOT)
        val labels=host.split('.')
        if(labels.size<2||labels.any{!label.matches(it)||it.startsWith("xn--")}||
            !tld.matches(labels.last())||labels.last() in blockedSuffixes||blocked(host))return null
        return host
    }

    /** Scope identifier only; a key is not itself an approval. */
    fun consentKey(entry:ExtensionArchiveStore.Entry,host:String):String?{
        val base=ExtensionCapabilityPolicy.key(entry,ExtensionCapabilityPolicy.AUDIO_SOURCE)?:return null
        val canonical=canonicalHost(host)?:return null
        return base+":https:"+canonical
    }

    /** Read only exact, canonical scopes and actual boolean grants. */
    fun approvedHosts(entry:ExtensionArchiveStore.Entry,records:Map<String,*>):List<String>{
        val base=ExtensionCapabilityPolicy.key(entry,ExtensionCapabilityPolicy.AUDIO_SOURCE)?:return emptyList()
        if(records[base]!=true)return emptyList()
        val prefix=base+":https:"
        val hosts=records.entries.asSequence().filter{it.key.startsWith(prefix)&&it.value==true}
            .map{it.key.removePrefix(prefix)}
            .filter{canonicalHost(it)==it}
            .sorted().toList()
        // Fail closed rather than grant an arbitrary subset of malformed state.
        return if(hosts.size<=MAX_APPROVED_HOSTS)hosts else emptyList()
    }

    fun canGrant(entry:ExtensionArchiveStore.Entry,host:String,records:Map<String,*>):Boolean{
        val key=consentKey(entry,host)?:return false
        val base=ExtensionCapabilityPolicy.key(entry,ExtensionCapabilityPolicy.AUDIO_SOURCE)?:return false
        if(records[base]!=true)return false
        val prefix=base+":https:"
        val current=records.entries.count{it.key.startsWith(prefix)&&it.value==true}
        return current<MAX_APPROVED_HOSTS||current==MAX_APPROVED_HOSTS&&records[key]==true
    }

    fun approved(entry:ExtensionArchiveStore.Entry,host:String,records:Map<String,*>):Boolean{
        val canonical=canonicalHost(host)?:return false
        return canonical in approvedHosts(entry,records)
    }

    class Request private constructor(val uri:URI,val host:String,val method:String,
        val headers:Map<String,String>,val timeoutMs:Long){
        companion object{
            internal fun checked(uri:URI,host:String,method:String,
                headers:Map<String,String>,timeoutMs:Long)=
                Request(uri,host,method,java.util.Collections.unmodifiableMap(LinkedHashMap(headers)),timeoutMs)
        }
    }

    /** Caller supplies only the exact host approved by the user for this
     * package digest. The broker must look up that approval, not derive it
     * from the untrusted URL. Initial policy deliberately has no request body. */
    fun validate(url:String,method:String?,headers:Map<String,String>,body:String?,
        timeoutMs:Long?,approvedHost:String):Request?=runCatching{
        require(url.length in 1..MAX_URL&&url.all{it.code in 33..126&&it!='\\'})
        val uri=URI(url)
        require(uri.scheme=="https"&&!uri.isOpaque&&uri.rawUserInfo==null&&uri.rawFragment==null)
        require(uri.port==-1||uri.port==443)
        val host=canonicalHost(uri.host?:error("Invalid host"))?:error("Invalid host")
        require(canonicalHost(approvedHost)==host)
        require(uri.rawAuthority?.lowercase(Locale.ROOT) in setOf(host,host+":443"))
        // Reject encoded ASCII control bytes and encoded backslashes anywhere
        // in the target; leave legitimate UTF-8 percent encoding intact.
        require(!Regex("(?i)%(?:0[0-9a-f]|1[0-9a-f]|7f|5c)").containsMatchIn(url))
        val verb=method?:"GET"
        require(verb=="GET"||verb=="HEAD")
        require(body==null)
        val timeout=timeoutMs?:DEFAULT_TIMEOUT_MS
        require(timeout in 1..MAX_TIMEOUT_MS)
        require(headers.size<=MAX_HEADERS)
        var total=0
        val checked=linkedMapOf<String,String>()
        for((name,value) in headers){
            require(name.length in 1..64&&name.all{it.code in 33..126})
            val key=name.lowercase(Locale.ROOT)
            require(key in allowedHeaders&&key !in checked)
            require(value.isNotEmpty()&&value==value.trim()&&value.all{it.code in 32..126})
            require(value.length<=MAX_HEADER_BYTES)
            total+=key.length+value.length
            require(total<=MAX_HEADER_BYTES)
            checked[key]=value
        }
        Request.checked(uri,host,verb,checked,timeout)
    }.getOrNull()

    /** Conservative IPv4-only public address policy for a future pinned
     * transport. Reject IPv6 (including mapped/transition addresses) until
     * its full special-purpose address policy and transport are implemented.
     * Input is binary resolver output, never an untrusted textual IP parser. */
    fun publicIpv4(bytes:ByteArray):Boolean{
        if(bytes.size!=4)return false
        val a=bytes[0].toInt() and 255
        val b=bytes[1].toInt() and 255
        val c=bytes[2].toInt() and 255
        return when{
            a==0||a==10||a==127||a>=224->false
            a==100&&b in 64..127->false
            a==169&&b==254->false
            a==172&&b in 16..31->false
            a==192&&(b==168||b==0||b==88&&c==99)->false
            a==198&&(b in 18..19||b==51&&c==100)->false
            a==203&&b==0&&c==113->false
            else->true
        }
    }

    /** Fail closed on mixed public/private or unsupported address families,
     * empty/excessive DNS answers. A second lookup cannot replace this list. */
    fun validateResolved(addresses:List<ByteArray>):Boolean=
        addresses.size in 1..16&&addresses.all(::publicIpv4)
}
