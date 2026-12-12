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

/** Explicit, read-only browsing using the existing library scope. Nothing
 * is persisted across account sign-out or workspace disposal. */
@Composable
internal fun SpotifyLibraryBrowser(account:SpotifyAccount,allowAlbums:Boolean,
    onOpen:(String)->Unit,onMix:(SpotifyTrack)->Unit){
    var albums by remember{mutableStateOf(false)}
    var selected by remember{mutableStateOf<SpotifyParser.AlbumRef?>(null)}
    if(allowAlbums)Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
        FilterChip(selected=!albums,onClick={albums=false;selected=null},label={Text("Liked songs")})
        FilterChip(selected=albums,onClick={albums=true;selected=null},label={Text("Saved albums")})
    }
    val album=selected
    when{
        !albums->key(account,"liked"){
            LibraryPages("liked songs",account::likedPage,{it.id}){track,busy->
                LibraryTrackRow(track,busy,onOpen,onMix)
            }
        }
        album==null->key(account,"albums"){
            LibraryPages("saved albums",account::savedAlbums,{it.id}){item,busy->
                Row(Modifier.fillMaxWidth().padding(vertical=4.dp)){
                    Column(Modifier.weight(1f)){
                        Text(item.title)
                        Text(item.artist,style=MaterialTheme.typography.bodySmall)
                    }
                    TextButton(enabled=!busy,onClick={selected=item}){Text("Tracks")}
                    TextButton(onClick={onOpen(item.url)}){Text("Open")}
                }
            }
        }
        else->key(account,"album",album.id){
            Row{
                TextButton(onClick={selected=null}){Text("All albums")}
                TextButton(onClick={onOpen(album.url)}){Text("Open album")}
            }
            Text(album.title,style=MaterialTheme.typography.titleMedium)
            LibraryPages("album tracks",{offset->account.albumPage(album,offset)},{it.id}){track,busy->
                LibraryTrackRow(track,busy,onOpen,onMix)
            }
        }
    }
}

@Composable
private fun LibraryTrackRow(track:SpotifyTrack,busy:Boolean,onOpen:(String)->Unit,onMix:(SpotifyTrack)->Unit){
    Row(Modifier.fillMaxWidth().padding(vertical=4.dp)){
        Column(Modifier.weight(1f)){
            Text(track.title)
            Text(listOf(track.artists,track.album).filter{it.isNotBlank()}.joinToString(" · "),
                style=MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick={onOpen(track.url)}){Text("Open")}
        TextButton(enabled=!busy,onClick={onMix(track)}){Text("Mix")}
    }
}

/** Render one bounded page at a time; offsets count raw provider entries.
 * Switch/close cancels the composable scope, so stale results cannot replace
 * another section. Refresh commits only after a successful first page.
 */
@Composable
private fun <T> LibraryPages(label:String,fetch:(Int)->SpotifyParser.Page<T>,
    identity:(T)->String,row:@Composable (T,Boolean)->Unit){
    val scope=rememberCoroutineScope()
    var current by remember{mutableStateOf<List<T>>(emptyList())}
    var next by remember{mutableStateOf<Int?>(0)}
    var offset by remember{mutableIntStateOf(0)}
    var previous by remember{mutableStateOf<List<Int>>(emptyList())}
    var loaded by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    fun load(request:Int,history:List<Int>){
        if(busy)return
        busy=true;error=""
        scope.launch{
            try{
                val result=withContext(Dispatchers.IO){fetch(request)}
                current=result.rows.distinctBy(identity)
                next=result.nextOffset
                previous=history
                offset=request
                loaded=true
            }catch(e:CancellationException){throw e}
            catch(e:SpotifyRequestException){
                error=e.message?:"Spotify request failed."
            }catch(_:Exception){error="Library page unavailable. Try again."}
            finally{busy=false}
        }
    }
    Text("Read-only $label · 20 items per request, first 500 entries.",
        style=MaterialTheme.typography.bodySmall)
    Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
        TextButton(enabled=!busy,onClick={load(0,emptyList())}){
            Text(if(loaded)"Refresh" else "Load")
        }
        TextButton(enabled=loaded&&!busy&&previous.isNotEmpty(),onClick={
            previous.lastOrNull()?.let{load(it,previous.dropLast(1))}
        }){Text("Previous")}
        TextButton(enabled=loaded&&!busy&&next!=null,onClick={
            next?.let{load(it,previous+offset)}
        }){Text("Next")}
    }
    if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
    if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
    if(loaded&&current.isEmpty())Text("No available metadata on this page.")
    if(loaded)Text("Page ${previous.size+1}",style=MaterialTheme.typography.bodySmall)
    LazyColumn(Modifier.fillMaxWidth().heightIn(max=420.dp)){
        items(current,key=identity){item->row(item,busy)}
    }
}
