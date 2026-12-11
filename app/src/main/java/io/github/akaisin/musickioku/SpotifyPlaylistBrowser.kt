package io.github.akaisin.musickioku

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Read-only Spotify library browser. No account edits or audio resolution. */
@Composable
internal fun SpotifyPlaylistBrowser(account:SpotifyAccount,onOpen:(String)->Unit,onMix:(SpotifyTrack)->Unit){
    val scope=rememberCoroutineScope()
    var playlists by remember{mutableStateOf<List<SpotifyParser.PlaylistRef>>(emptyList())}
    var tracks by remember{mutableStateOf<List<SpotifyTrack>>(emptyList())}
    var selected by remember{mutableStateOf<SpotifyParser.PlaylistRef?>(null)}
    var playlistNext by remember{mutableStateOf<Int?>(0)}
    var trackNext by remember{mutableStateOf<Int?>(0)}
    var busy by remember{mutableStateOf(false)}
    var failure by remember{mutableStateOf("")}
    var listLoaded by remember{mutableStateOf(false)}
    var tracksLoaded by remember{mutableStateOf(false)}

    fun load(){
        if(busy)return
        val target=selected
        val offset=(if(target==null)playlistNext else trackNext)?:return
        busy=true;failure=""
        scope.launch{
            try{
                if(target==null){
                    val page=withContext(Dispatchers.IO){account.playlists(offset)}
                    playlists=(playlists+page.rows).distinctBy{it.id}
                    playlistNext=page.nextOffset
                    listLoaded=true
                }else{
                    val page=withContext(Dispatchers.IO){account.playlistItems(target.id,offset)}
                    tracks=tracks+page.rows // repeated track IDs are valid
                    trackNext=page.nextOffset
                    tracksLoaded=true
                }
            }catch(e:CancellationException){throw e}
            catch(e:SpotifyRequestException){
                failure=when(e.statusCode){
                    403->"Access denied. Check playlist permissions or sign out and reconnect to grant playlist access."
                    404->"This playlist is unavailable through the Spotify API."
                    429->"Spotify rate limit reached. Try later."
                    else->e.message.orEmpty()
                }
            }catch(_:Exception){failure="Spotify playlist request failed."}
            finally{busy=false}
        }
    }

    val target=selected
    Text("Read-only playlist library · up to 500 entries per list. Playback opens Spotify.",
        style=MaterialTheme.typography.bodySmall)
    if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
    if(failure.isNotBlank())Text(failure,color=MaterialTheme.colorScheme.error)
    if(target==null){
        if(listLoaded&&playlists.isEmpty())Text("No accessible playlists found.")
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=420.dp)){
            items(playlists,key={it.id}){playlist->
                Row(Modifier.fillMaxWidth().padding(vertical=4.dp)){
                    Column(Modifier.weight(1f)){
                        Text(playlist.title)
                        if(playlist.owner.isNotBlank())Text(playlist.owner,style=MaterialTheme.typography.bodySmall)
                    }
                    TextButton(enabled=!busy,onClick={
                        selected=playlist;tracks=emptyList();trackNext=0;tracksLoaded=false;failure=""
                        load()
                    }){Text("Tracks")}
                    TextButton(onClick={onOpen(playlist.url)}){Text("Open")}
                }
            }
        }
    }else{
        Row{
            TextButton(enabled=!busy,onClick={selected=null;tracks=emptyList();failure=""}){Text("All playlists")}
            TextButton(onClick={onOpen(target.url)}){Text("Open playlist")}
        }
        Text(target.title,style=MaterialTheme.typography.titleMedium)
        if(tracksLoaded&&tracks.isEmpty())Text("No available song metadata.")
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=420.dp)){
            items(tracks){track->
                Row(Modifier.fillMaxWidth().padding(vertical=4.dp)){
                    Column(Modifier.weight(1f)){
                        Text(track.title)
                        Text(track.artists,style=MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick={onOpen(track.url)}){Text("Open")}
                    TextButton(enabled=!busy,onClick={onMix(track)}){Text("Mix")}
                }
            }
        }
    }
    val hasNext=if(target==null)playlistNext!=null else trackNext!=null
    if(hasNext)Button(enabled=!busy,onClick={load()}){
        Text(if(failure.isNotBlank())"Retry" else if(if(target==null)listLoaded else tracksLoaded)"Load more" else "Load playlists")
    }
}
