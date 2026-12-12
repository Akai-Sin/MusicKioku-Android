package io.github.akaisin.musickioku

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SpotifyWorkspace(account: SpotifyAccount, page: String,onSource:(ProviderSourceRequest)->Unit) {
    val status by account.status.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var client by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var loaded by remember { mutableStateOf(false) }
    var tracks by remember { mutableStateOf<List<SpotifyTrack>>(emptyList()) }
    var mixSeed by remember { mutableStateOf<SpotifyTrack?>(null) }
    fun open(uri: Uri) {
        try { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        catch (_: Exception) { error = "No browser or compatible app available." }
    }
    fun task(block: suspend () -> Unit) {
        busy=true; error=""
        scope.launch {
            try { block() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { error = e.message?.take(160) ?: "Spotify request failed." }
            finally { busy=false }
        }
    }
    LaunchedEffect(status.connected) { if(!status.connected) { tracks=emptyList(); loaded=false; mixSeed=null } }
    Text("Spotify $page",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold,modifier=Modifier.padding(vertical=10.dp))
    if (!status.connected) {
        Text("Use your own registered Spotify app Client ID. Sign-in uses Spotify's official browser page for read-only library and playlist access.")
        OutlinedTextField(client,{client=it.trim().take(32)},label={Text("Spotify Client ID")},singleLine=true,modifier=Modifier.fillMaxWidth(),enabled=!busy)
        Text("Redirect URI: ${SpotifyPkce.REDIRECT}",style=MaterialTheme.typography.bodySmall)
        Row {
            Button(enabled=SpotifyPkce.validClientId(client)&&!busy,onClick={
                task { val uri=withContext(Dispatchers.IO){account.begin(client)}; open(uri) }
            }){Text(if(status.pending)"Restart login" else "Connect")}
            TextButton(enabled=!busy,onClick={open(Uri.parse("https://developer.spotify.com/dashboard"))}){Text("Dashboard")}
        }
        if (status.pending) Text("Waiting for browser authorization.")
        TextButton(enabled=!busy,onClick={task { withContext(Dispatchers.IO){account.logout()} }}){Text("Reset local session")}
    } else {
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Text("Connected",modifier=Modifier.padding(top=12.dp))
            TextButton(enabled=!busy,onClick={task { withContext(Dispatchers.IO){account.logout()}; tracks=emptyList(); loaded=false }}){Text("Sign out")}
        }
        if(page=="Home" || page=="Search") {
            OutlinedTextField(query,{query=it.take(200)},label={Text("Search tracks")},singleLine=true,modifier=Modifier.fillMaxWidth(),enabled=!busy)
            Button(enabled=query.isNotBlank()&&!busy,onClick={task {
                val q=query.trim(); tracks=emptyList(); loaded=false
                tracks=withContext(Dispatchers.IO){account.search(q)}; loaded=true
            }}){Text("Search")}
        } else if(page=="Library" || page=="Liked songs") {
            SpotifyLibraryBrowser(account,allowAlbums=page=="Library",
                onOpen={open(Uri.parse(it))},onMix={mixSeed=it})
        } else if(page=="Playlists"){
            SpotifyPlaylistBrowser(account,onOpen={open(Uri.parse(it))},onMix={mixSeed=it})
        } else Text("Account editing is not implemented.")
        if(busy) LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
        if(loaded && tracks.isEmpty()) Text("No tracks found.")
        if(page=="Home"||page=="Search")LazyColumn(Modifier.fillMaxWidth().heightIn(max=420.dp)){
            items(tracks,key={it.id}){track ->
                Row(Modifier.fillMaxWidth().padding(vertical=4.dp)){
                    Column(Modifier.weight(1f)){
                        Text(track.title,fontWeight=FontWeight.SemiBold)
                        Text(listOf(track.artists,track.album).filter{it.isNotBlank()}.joinToString(" · "),style=MaterialTheme.typography.bodySmall)
                    }
                    TextButton(onClick={open(Uri.parse(track.url))}){Text("Open")}
                    TextButton(enabled = !busy, onClick = { mixSeed = track }) { Text("Mix") }
                    TextButton(enabled=!busy,onClick={
                        ProviderSourceKey.of("Spotify",track.id)?.let{onSource(ProviderSourceRequest(it,track.title,track.artists))}
                    }){Text("Source")}
                }
            }
        }
    }
    if(status.message.isNotBlank()) Text(status.message,color=MaterialTheme.colorScheme.onSurfaceVariant)
    if(error.isNotBlank()) Text(error,color=MaterialTheme.colorScheme.error)
    TextButton(onClick={open(Uri.parse("https://open.spotify.com/"))}){Text("Open official Spotify")}
    Text("Playback opens Spotify; native streaming is not implemented.",style=MaterialTheme.typography.bodySmall)
    if (status.connected) mixSeed?.let { track ->
        ProviderMixDialog(
            title = track.title,
            canMixArtist = track.artistId != null || !track.artistNames.firstOrNull().isNullOrBlank(),
            canMixAlbum = track.albumId != null,
            canMixSimilar = true,
            canMixHome = true,
            description = "Spotify search and artist releases; Smart mix also uses your liked songs. Not Spotify Radio.",
            load = { mode -> ProviderMixCatalog.spotify(account, track, mode)?.map {
                ProviderMixResult(it.title, it.artists, it.url)
            } },
            onOpen = { open(Uri.parse(it)) },
            onDismiss = { mixSeed = null },
        )
    }
}
