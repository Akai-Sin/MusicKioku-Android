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

@Composable
internal fun YouTubePlaylistDialog(
    catalog: YouTubeCatalog,
    id: String,
    card: CatalogParser.HomeCard,
    onOpen: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var page by remember(id) { mutableStateOf<CatalogParser.PlaylistPage?>(null) }
    var seen by remember(id) { mutableStateOf(emptySet<String>()) }
    var station by remember(id) { mutableStateOf<List<CatalogTrack>?>(null) }
    var busy by remember(id) { mutableStateOf(true) }
    var error by remember(id) { mutableStateOf<String?>(null) }

    suspend fun fetch(token: String? = null) {
        busy = true
        error = null
        try {
            val result = withContext(Dispatchers.IO) { catalog.playlist(id, token) }
            val prior = page
            if (token != null && prior != null) {
                seen += token
                page = prior.copy(tracks = (prior.tracks + result.tracks).take(500), continuation = result.continuation)
            } else {
                page = result
                seen = emptySet()
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "YouTube Music could not load this playlist."
        } finally {
            busy = false
        }
    }

    LaunchedEffect(id) { fetch() }

    val current = page
    val radioId = current?.mixId
    val seed = current?.tracks?.firstOrNull()
    val showingRadio = station != null
    val visible = station ?: current?.tracks.orEmpty()
    val next = current?.takeIf { it.tracks.size < 500 }?.continuation?.takeIf { it !in seen && seen.size < 4 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (showingRadio) "Playlist radio" else current?.title?.ifBlank { card.title } ?: card.title, maxLines = 2) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if (!busy && error == null && visible.isEmpty()) Text("No tracks found.")
                if (current == null && !busy && error != null) {
                    TextButton(onClick = { scope.launch { fetch() } }) { Text("Retry") }
                }
                if (!showingRadio && radioId != null && seed != null) {
                    TextButton(enabled = !busy, onClick = {
                        busy = true
                        error = null
                        scope.launch {
                            try {
                                station = withContext(Dispatchers.IO) { catalog.radio(seed.id, radioId) }
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                error = "YouTube Music could not load this playlist radio."
                            } finally {
                                busy = false
                            }
                        }
                    }) { Text("Start playlist radio") }
                }
                LazyColumn(Modifier.heightIn(max = 320.dp)) {
                    items(visible) { track ->
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(track.title)
                                if (track.artist.isNotBlank()) Text(track.artist, style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = { onOpen(track.officialUrl) }) { Text("Open") }
                        }
                    }
                    if (!showingRadio && next != null) item {
                        TextButton(enabled = !busy, onClick = { scope.launch { fetch(next) } }) { Text("Load more") }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        dismissButton = {
            if (showingRadio) TextButton(onClick = { station = null; error = null }) { Text("Playlist tracks") }
            else TextButton(onClick = { onOpen(card.url) }) { Text("Open playlist") }
        },
    )
}
