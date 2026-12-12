package io.github.akaisin.musickioku

import java.net.URI
import java.util.Locale

/** A catalog identity is never a playback URI. Only a user-confirmed
 * binding to a currently available local library entry can resolve here. */
internal data class ProviderSourceKey private constructor(val value:String){
    companion object {
        fun of(provider:String,id:String):ProviderSourceKey? = when{
            provider=="YouTube"&&id.matches(Regex("[A-Za-z0-9_-]{11}"))->ProviderSourceKey("yt:$id")
            provider=="Spotify"&&id.matches(Regex("[A-Za-z0-9]{22}"))->ProviderSourceKey("sp:$id")
            else->null
        }
    }
}
internal data class ProviderSourceRequest(val key:ProviderSourceKey,val title:String,val artist:String)
internal object ProviderSourceResolver{
    private val declaredFormats=setOf("audio/flac","audio/x-flac","application/dash+xml",
        "application/x-mpegurl","audio/opus")
    private val catalogDomains=setOf("youtube.com","youtu.be","youtube-nocookie.com","googlevideo.com","spotify.com")
    fun eligible(uri:String,mime:String?):Boolean{
        if(uri.length !in 1..8192)return false
        val parsed=runCatching{URI(uri)}.getOrNull()?:return false
        if(parsed.isOpaque||parsed.userInfo!=null||parsed.fragment!=null)return false
        if(parsed.scheme=="content")return !parsed.authority.isNullOrBlank()
        if(parsed.scheme!="https"||mime?.lowercase(Locale.ROOT) !in declaredFormats)return false
        if(parsed.port!=-1&&parsed.port !in 1..65535)return false
        val host=parsed.host?.lowercase(Locale.ROOT)?.trimEnd('.')?:return false
        return host.isNotBlank()&&catalogDomains.none{host==it||host.endsWith(".$it")}
    }
    /** No fuzzy matching, no network, and no fallback to a catalog URL. */
    fun <T> resolve(boundUri:String?,library:List<T>,uri:(T)->String,mime:(T)->String?):T?{
        if(boundUri==null)return null
        return library.firstOrNull{uri(it)==boundUri&&eligible(uri(it),mime(it))}
    }
}
