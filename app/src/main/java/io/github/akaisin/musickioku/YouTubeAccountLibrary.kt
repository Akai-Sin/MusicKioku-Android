package io.github.akaisin.musickioku

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import java.net.URLEncoder
import javax.net.ssl.HttpsURLConnection

/** Official YouTube Data API subset, separate from guest Music browse.
 * The caller must obtain a short-lived, consented youtube.readonly token.
 * No browser cookies, refresh tokens, account writes or streaming URLs.
 */
internal object YouTubeAccountLibrary {
    const val SCOPE="https://www.googleapis.com/auth/youtube.readonly"
    private const val ORIGIN="https://youtube.googleapis.com/youtube/v3/"
    private val videoId=Regex("[A-Za-z0-9_-]{11}")
    private val listId=Regex("[A-Za-z0-9_-]{2,150}")
    private val cursor=Regex("[A-Za-z0-9_+=/-]{1,2048}")
    data class Playlist(val id:String,val title:String,val owner:String){
        val url:String get()="https://www.youtube.com/playlist?list=$id"
    }
    data class Video(val id:String,val title:String,val channel:String){
        val url:String get()="https://www.youtube.com/watch?v=$id"
    }
    data class Page<T>(val rows:List<T>,val next:String?)
    enum class Kind{PLAYLISTS,LIKED,ITEMS}
    internal fun requestUrl(kind:Kind,playlist:String?=null,page:String?=null):String{
        require(page==null||cursor.matches(page))
        require(if(kind==Kind.ITEMS)playlist!=null&&listId.matches(playlist) else playlist==null)
        val params=linkedMapOf("part" to "snippet","maxResults" to "50")
        val endpoint=when(kind){
            Kind.PLAYLISTS->{params["mine"]="true";"playlists"}
            Kind.LIKED->{params["myRating"]="like";"videos"}
            Kind.ITEMS->{params["playlistId"]=checkNotNull(playlist);"playlistItems"}
        }
        if(page!=null)params["pageToken"]=page
        return ORIGIN+endpoint+"?"+params.entries.joinToString("&"){
            URLEncoder.encode(it.key,"UTF-8")+"="+URLEncoder.encode(it.value,"UTF-8")
        }
    }
    private fun <T> parse(root:JSONObject,row:(JSONObject)->T?):Page<T>{
        val items=root.getJSONArray("items")
        check(items.length()<=50){"Unexpected YouTube page size."}
        val rows=(0 until items.length()).mapNotNull{items.optJSONObject(it)?.let(row)}
        val next=root.optString("nextPageToken").takeIf{items.length()>0&&cursor.matches(it)}
        return Page(rows,next)
    }
    internal fun playlistsPage(root:JSONObject):Page<Playlist> = parse(root){item->
        val id=item.optString("id")
        val snippet=item.optJSONObject("snippet")
        val title=snippet?.optString("title").orEmpty().trim().take(500)
        if(!listId.matches(id)||title.isBlank())null
        else Playlist(id,title,snippet?.optString("channelTitle").orEmpty().take(500))
    }
    internal fun videosPage(root:JSONObject,playlistItems:Boolean):Page<Video> = parse(root){item->
        val snippet=item.optJSONObject("snippet")
        val id=if(playlistItems)snippet?.optJSONObject("resourceId")?.optString("videoId").orEmpty()
            else item.optString("id")
        val title=snippet?.optString("title").orEmpty().trim().take(500)
        val channel=if(playlistItems)snippet?.optString("videoOwnerChannelTitle").orEmpty()
            else snippet?.optString("channelTitle").orEmpty()
        // Do not represent deleted/private placeholders as playable songs.
        if(!videoId.matches(id)||title.isBlank()||title in setOf("Deleted video","Private video"))null
        else Video(id,title,channel.take(500))
    }
    internal fun playlists(accessToken:String,page:String?=null):Page<Playlist> =
        playlistsPage(get(accessToken,requestUrl(Kind.PLAYLISTS,page=page)))
    internal fun liked(accessToken:String,page:String?=null):Page<Video> =
        videosPage(get(accessToken,requestUrl(Kind.LIKED,page=page)),false)
    internal fun items(accessToken:String,playlist:String,page:String?=null):Page<Video> =
        videosPage(get(accessToken,requestUrl(Kind.ITEMS,playlist,page)),true)

    private fun get(token:String,url:String):JSONObject{
        require(token.length in 1..8192&&token.all{it.code in 33..126}){"Invalid authorization."}
        val connection=URL(url).openConnection() as HttpsURLConnection
        try{
            connection.requestMethod="GET"
            connection.instanceFollowRedirects=false
            connection.connectTimeout=8000
            connection.readTimeout=10000
            connection.setRequestProperty("Accept","application/json")
            connection.setRequestProperty("Authorization","Bearer $token")
            val code=connection.responseCode
            check(code in 200..299){when(code){
                401->"YouTube authorization expired. Reconnect."
                403->"YouTube access or quota unavailable."
                429->"YouTube rate limit reached. Try later."
                else->"YouTube library request failed (HTTP $code)."
            }}
            return connection.inputStream.use{input->
                val out=ByteArrayOutputStream()
                val buffer=ByteArray(8192)
                while(true){
                    val n=input.read(buffer)
                    if(n<0)break
                    check(out.size()+n<=2_097_152){"YouTube response too large."}
                    out.write(buffer,0,n)
                }
                JSONObject(out.toByteArray().toString(Charsets.UTF_8))
            }
        }finally{connection.disconnect()}
    }
}
