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
fun OnlineWorkspace(provider: String, page: String, spotify: SpotifyAccount) {
    if (provider == "Spotify") { SpotifyWorkspace(spotify, page); return }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val catalog = remember { YouTubeCatalog() }
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<CatalogTrack>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var searched by remember { mutableStateOf(false) }
    var submitted by remember { mutableStateOf("") }
    var failure by remember { mutableStateOf("") }
    var mixSeed by remember { mutableStateOf<CatalogTrack?>(null) }

    fun open(url: Uri) {
        try { context.startActivity(Intent(Intent.ACTION_VIEW, url)) }
        catch (_: Exception) { failure = "No browser or compatible app is available." }
    }
    fun externalSearch(q: String) {
        if (provider == "YouTube") open(Uri.parse("https://music.youtube.com/search").buildUpon().appendQueryParameter("q",q).build())
        else open(Uri.parse("https://open.spotify.com").buildUpon().appendPath("search").appendPath(q).build())
    }
    Text("$provider $page",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold,modifier=Modifier.padding(vertical=12.dp))
    if(page != "Home" && page != "Search") {
        Text("Account library and likes are not connected yet.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick={open(Uri.parse(if(provider=="YouTube")"https://music.youtube.com/library" else "https://open.spotify.com/collection"))}) {
            Text("Open official library")
        }
        return
    }
    OutlinedTextField(query,{query=it.take(200)},label={Text("Search songs")},singleLine=true,enabled=!loading,modifier=Modifier.fillMaxWidth())
    if(provider=="YouTube") {
        Text("Guest catalog search · Query sent to YouTube Music only after tapping Search. Playback opens the official service.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Button(enabled=query.isNotBlank() && !loading,onClick={
                val q=query.trim()
                loading=true; failure=""; results=emptyList(); searched=false; submitted=q
                scope.launch {
                    try {
                        results=withContext(Dispatchers.IO){catalog.search(q)}
                        searched=true
                    } catch(e: CancellationException){throw e}
                    catch(e: Exception){failure=e.message?.take(200) ?: "Catalog unavailable."}
                    finally {loading=false}
                }
            }){Text("Search")}
            TextButton(enabled=query.isNotBlank(),onClick={externalSearch(query.trim())}){Text("Open in YouTube")}
        }
        if(loading) LinearProgressIndicator(modifier=Modifier.fillMaxWidth())
        if(searched) Text("${results.size} results for $submitted",color=MaterialTheme.colorScheme.onSurfaceVariant)
        if(searched && results.isEmpty()) Text("No songs found.")
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=520.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
            items(results,key={it.id}){ track ->
                Row(Modifier.fillMaxWidth().padding(vertical=4.dp),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
                    Column(Modifier.weight(1f)){
                        Text(track.title,fontWeight=FontWeight.SemiBold)
                        Text(listOf(track.artist,track.album).filter{it.isNotBlank()}.joinToString(" · "),color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton(onClick={open(Uri.parse(track.officialUrl))}){Text("Open")}
                    TextButton(onClick = { mixSeed = track }) { Text("Mix") }
                }
            }
        }
    } else {
        Text("Spotify native catalog and playback are not connected yet. Search opens Spotify.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Button(enabled=query.isNotBlank(),onClick={externalSearch(query.trim())}){Text("Search in Spotify")}
        TextButton(onClick={open(Uri.parse("https://open.spotify.com/"))}){Text("Open Spotify")}
    }
    if(failure.isNotBlank()) Text(failure,color=MaterialTheme.colorScheme.error)
    mixSeed?.let { track ->
        ProviderMixDialog(
            title = track.title,
            canMixArtist = track.artistId != null || !track.artistNames.firstOrNull().isNullOrBlank(),
            canMixSimilar = true,
            canMixAlbum = track.albumId != null,
            load = { mode -> ProviderMixCatalog.youtube(catalog, track, mode)?.map {
                ProviderMixResult(it.title, it.artist, it.officialUrl)
            } },
            onOpen = { open(Uri.parse(it)) },
            onDismiss = { mixSeed = null },
        )
    }
}
