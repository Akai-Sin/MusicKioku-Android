package io.github.akaisin.musickioku

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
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
internal fun OnlineWorkspace(provider: String, page: String, spotify: SpotifyAccount,
    onSource:(ProviderSourceRequest)->Unit) {
    if (provider == "Spotify") { SpotifyWorkspace(spotify, page,onSource); return }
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
    var playlistCard by remember { mutableStateOf<CatalogParser.HomeCard?>(null) }
    var showHome by remember { mutableStateOf(page == "Home") }
    var home by remember { mutableStateOf<CatalogParser.HomePage?>(null) }
    var homeTokens by remember { mutableStateOf(emptySet<String>()) }

    fun open(url: Uri) {
        try { context.startActivity(Intent(Intent.ACTION_VIEW, url)) }
        catch (_: Exception) { failure = "No browser or compatible app is available." }
    }
    fun source(track:CatalogTrack){
        ProviderSourceKey.of("YouTube",track.id)?.let{onSource(ProviderSourceRequest(it,track.title,track.artist))}
    }
    fun externalSearch(q: String) {
        if (provider == "YouTube") open(Uri.parse("https://music.youtube.com/search").buildUpon().appendQueryParameter("q",q).build())
        else open(Uri.parse("https://open.spotify.com").buildUpon().appendPath("search").appendPath(q).build())
    }
    fun loadHome(params: String? = null, token: String? = null) {
        if (loading || (token != null && (homeTokens.size >= 4 || token in homeTokens))) return
        showHome = true
        loading = true
        failure = ""
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { catalog.home(params, token) }
                val current = home
                if (token != null && current != null) {
                    homeTokens += token
                    home = current.copy(shelves = current.shelves + result.shelves, continuation = result.continuation)
                } else {
                    homeTokens = emptySet()
                    home = result
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failure = "YouTube Music home is unavailable."
            } finally {
                loading = false
            }
        }
    }
    Text("$provider $page",style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold,modifier=Modifier.padding(vertical=12.dp))
    if(page != "Home" && page != "Search") {
        if(provider=="YouTube"&&page in setOf("Library","Liked songs","Playlists")){
            key(page){YouTubeAuthorizationPanel(page,onOpen={open(Uri.parse(it))})}
        }else Text("Account library is unavailable on this page.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick={open(Uri.parse(if(provider=="YouTube")"https://music.youtube.com/library" else "https://open.spotify.com/collection"))}) {
            Text("Open official library")
        }
        return
    }
    OutlinedTextField(query,{query=it.take(200)},label={Text("Search songs")},singleLine=true,enabled=!loading,modifier=Modifier.fillMaxWidth())
    if(provider=="YouTube") {
        Text("Guest catalog · Playback opens YouTube Music.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            Button(enabled=query.isNotBlank() && !loading,onClick={
                val q=query.trim()
                showHome=false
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
        if (page == "Home" && (!showHome || home == null)) {
            TextButton(enabled = !loading, onClick = {
                if (home == null) loadHome() else { showHome = true; failure = "" }
            }) { Text("Home picks") }
        }
        if (showHome) {
            home?.let { feed ->
                if (feed.chips.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(feed.chips) { chip ->
                        FilterChip(selected = chip.selected, enabled = !loading,
                            onClick = { loadHome(params = chip.params) }, label = { Text(chip.title) })
                    }
                }
                if (feed.shelves.isEmpty() && !loading) Text("No home picks found.")
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    feed.shelves.forEach { shelf ->
                        item { Text(shelf.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 10.dp)) }
                        items(shelf.tracks) { track ->
                            YouTubeCatalogRow(track.title, listOf(track.artist, track.album).filter(String::isNotBlank).joinToString(" · "),
                                { open(Uri.parse(track.officialUrl)) }, { mixSeed = track },onSource={source(track)})
                        }
                        items(shelf.cards) { card ->
                            YouTubeCatalogRow(card.title, card.subtitle, { open(Uri.parse(card.url)) },
                                card.track?.let { track -> { mixSeed = track } },
                                onBrowse=card.guestPlaylistId?.let { { playlistCard=card } },
                                onSource=card.track?.let{track->{source(track)}})
                        }
                    }
                    val next = feed.continuation
                    if (next != null && homeTokens.size < 4 && next !in homeTokens) item {
                        TextButton(enabled = !loading, onClick = { loadHome(token = next) }) { Text("Load more") }
                    }
                }
            }
        } else {
            if(searched) Text("${results.size} results for $submitted",color=MaterialTheme.colorScheme.onSurfaceVariant)
            if(searched && results.isEmpty()) Text("No songs found.")
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=520.dp),verticalArrangement=Arrangement.spacedBy(4.dp)) {
                items(results,key={it.id}){ track ->
                    YouTubeCatalogRow(track.title, listOf(track.artist, track.album).filter(String::isNotBlank).joinToString(" · "),
                        { open(Uri.parse(track.officialUrl)) }, { mixSeed = track },onSource={source(track)})
                }
            }
        }
    } else {
        Text("Spotify native catalog and playback are not connected yet. Search opens Spotify.",color=MaterialTheme.colorScheme.onSurfaceVariant)
        Button(enabled=query.isNotBlank(),onClick={externalSearch(query.trim())}){Text("Search in Spotify")}
        TextButton(onClick={open(Uri.parse("https://open.spotify.com/"))}){Text("Open Spotify")}
    }
    if(failure.isNotBlank()) Text(failure,color=MaterialTheme.colorScheme.error)
    playlistCard?.let { card ->
        val id=card.guestPlaylistId
        if(id!=null) key(id){
            GuestPlaylistDialog(catalog,id,card.title,
                onOpen={open(Uri.parse(it))},
                onMix={playlistCard=null;mixSeed=it},
                onDismiss={playlistCard=null})
        }
    }
    mixSeed?.let { track ->
        ProviderMixDialog(
            title = track.title,
            canMixArtist = track.artistId != null || !track.artistNames.firstOrNull().isNullOrBlank(),
            canMixSimilar = true,
            canMixAlbum = track.albumId != null,
            canMixHome = true,
            load = { mode -> ProviderMixCatalog.youtube(catalog, track, mode)?.map {
                ProviderMixResult(it.title, it.artist, it.officialUrl)
            } },
            onOpen = { open(Uri.parse(it)) },
            onDismiss = { mixSeed = null },
        )
    }
}

@Composable
private fun YouTubeCatalogRow(title: String, subtitle: String, onOpen: () -> Unit,
    onMix: (() -> Unit)?, onBrowse:(()->Unit)?=null,onSource:(()->Unit)?=null) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            if (subtitle.isNotBlank()) Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(onClick = onOpen) { Text("Open") }
        if(onBrowse!=null)TextButton(onClick=onBrowse){Text("Tracks")}
        if (onMix != null) TextButton(onClick = onMix) { Text("Mix") }
        if (onSource != null) TextButton(onClick = onSource) { Text("Source") }
    }
}
