package io.github.akaisin.musickioku

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** User chooses an existing authorized library file or declared direct source.
 * The normal playback pipeline remains responsible for actual stream validation. */
@Composable
internal fun ProviderSourceDialog(request:ProviderSourceRequest,library:List<Song>,
    boundUri:String?,canPlay:Boolean,onPlay:(Song)->Unit,onForget:()->Unit,onDismiss:()->Unit){
    var selected by remember(request.key){mutableStateOf(boundUri)}
    var filter by remember(request.key){mutableStateOf("")}
    val eligible=remember(library){library.filter{ProviderSourceResolver.eligible(it.uri,it.mimeType)}}
    val chosen=ProviderSourceResolver.resolve(selected,eligible,Song::uri,Song::mimeType)
    val visible=remember(eligible,filter,selected){
        eligible.asSequence().filter{
            it.uri==selected||filter.isBlank()||
                listOf(it.title,it.artist,it.album).any{value->value.contains(filter.trim(),true)}
        }.take(100).toList()
    }
    AlertDialog(onDismissRequest=onDismiss,
        title={Text("Library source",maxLines=2)},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text(request.title)
                if(request.artist.isNotBlank())Text(request.artist,style=MaterialTheme.typography.bodySmall)
                Text("Choose the matching file or direct audio source you have permission to play. Catalog access alone does not authorize audio playback.",style=MaterialTheme.typography.bodySmall)
                if(boundUri!=null&&ProviderSourceResolver.resolve(boundUri,eligible,Song::uri,Song::mimeType)==null)
                    Text("The previously linked source is no longer available.",color=MaterialTheme.colorScheme.error)
                OutlinedTextField(filter,{filter=it.take(200)},label={Text("Find library source")},singleLine=true,modifier=Modifier.fillMaxWidth())
                if(visible.isEmpty())Text("No matching eligible source. Import audio or add an authorized HTTPS source in Local Library first.")
                LazyColumn(Modifier.fillMaxWidth().heightIn(max=280.dp)){
                    items(visible,key={it.uri}){song->
                        Row(Modifier.fillMaxWidth().padding(vertical=3.dp)){
                            RadioButton(selected=selected==song.uri,onClick={selected=song.uri})
                            Column(Modifier.weight(1f)){
                                Text(song.title)
                                Text(listOf(song.artist,song.album).filter{it.isNotBlank()}.joinToString(" · "),style=MaterialTheme.typography.bodySmall)
                                Text(if(song.uri.startsWith("content:"))"Local library file" else "Declared HTTPS audio",
                                    style=MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                if(eligible.size>100)Text("Showing up to 100 matches. Refine the search.",style=MaterialTheme.typography.bodySmall)
                if(boundUri!=null)TextButton(onClick={onForget();selected=null}){Text("Forget link")}
            }
        },
        confirmButton={TextButton(enabled=chosen!=null&&canPlay,onClick={chosen?.let(onPlay)}){
            Text("Link & play")
        }},
        dismissButton={TextButton(onClick=onDismiss){Text("Cancel")}})
}
