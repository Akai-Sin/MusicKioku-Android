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

/** Guest playlist metadata only. Fetch after the explicit Tracks action;
 * follow continuation tokens only from this dialog's own response.
 */
@Composable
internal fun GuestPlaylistDialog(catalog:YouTubeCatalog,id:String,initialTitle:String,
    onOpen:(String)->Unit,onMix:(CatalogTrack)->Unit,onDismiss:()->Unit){
    val scope=rememberCoroutineScope()
    var title by remember{mutableStateOf(initialTitle)}
    var tracks by remember{mutableStateOf<List<CatalogTrack>>(emptyList())}
    var next by remember{mutableStateOf<String?>(null)}
    var seen by remember{mutableStateOf(emptySet<String>())}
    var loaded by remember{mutableStateOf(false)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf(false)}
    fun fetch(token:String?){
        if(busy||(token!=null&&(token in seen||seen.size>=4||tracks.size>=500)))return
        busy=true;error=false
        scope.launch{
            try{
                val page=withContext(Dispatchers.IO){catalog.playlist(id,token)}
                if(token!=null)seen=seen+token
                title=page.title?:title
                tracks=(if(token==null)page.tracks else tracks+page.tracks).take(500)
                next=page.continuation?.takeIf{it !in seen&&page.tracks.isNotEmpty()&&seen.size<4&&tracks.size<500}
                loaded=true
            }catch(e:CancellationException){throw e}
            catch(_:Exception){error=true}
            finally{busy=false}
        }
    }
    LaunchedEffect(id){fetch(null)}
    AlertDialog(onDismissRequest=onDismiss,
        title={Text(title,maxLines=2)},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("Guest playlist · up to 500 tracks · playback opens YouTube Music.",
                    style=MaterialTheme.typography.bodySmall)
                if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(error)Text("Playlist page unavailable.",color=MaterialTheme.colorScheme.error)
                if(loaded&&tracks.isEmpty())Text("No song metadata found.")
                LazyColumn(Modifier.heightIn(max=360.dp)){
                    // No media-ID key: duplicate playlist entries are valid.
                    items(tracks){track->
                        Row(Modifier.fillMaxWidth().padding(vertical=4.dp)){
                            Column(Modifier.weight(1f)){
                                Text(track.title)
                                Text(track.artist,style=MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick={onOpen(track.officialUrl)}){Text("Open")}
                            TextButton(onClick={onMix(track)}){Text("Mix")}
                        }
                    }
                }
                if(!busy&&(!loaded||next!=null))TextButton(onClick={fetch(if(loaded)next else null)}){
                    Text(if(error)"Retry page" else "Load more")
                }
            }
        },
        confirmButton={TextButton(onClick=onDismiss){Text("Close")}},
        dismissButton={TextButton(onClick={onOpen("https://music.youtube.com/playlist?list=$id")}){Text("Open playlist")}})
}
