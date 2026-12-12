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
import kotlinx.coroutines.withContext

@Composable
internal fun ProviderMixDialog(
    title: String,
    canMixArtist: Boolean,
    canMixSimilar: Boolean = false,
    canMixAlbum: Boolean = false,
    canMixHome: Boolean = false,
    load: (String) -> List<ProviderMixResult>?,
    onOpen: (String) -> Unit,
    onDismiss: () -> Unit,
    description: String? = null,
) {
    var session by remember { mutableStateOf(ProviderMixSession()) }
    val request = session.request
    val mode = request?.mode
    val loading = session.loading
    val results = session.results
    val error = session.error

    LaunchedEffect(request) {
        val selected = request ?: return@LaunchedEffect
        if (!session.loading) return@LaunchedEffect
        try {
            val fetched = withContext(Dispatchers.IO) { load(selected.mode) }
            session = session.finish(selected, fetched)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            session = session.finish(selected, null, "The provider could not load this mix.")
        }
    }

    fun choose(next: String) {
        session = session.choose(next)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Mix from $title", maxLines = 2) },
        text = {
            when {
                mode == null -> LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    description?.let { note -> item { Text(note,style=MaterialTheme.typography.bodySmall) } }
                    if (canMixSimilar) item { TextButton(onClick = { choose("similar") }) { Text("Similar tracks") } }
                    if (canMixHome) item { TextButton(onClick = { choose("ai") }) { Text("Smart mix") } }
                    item { TextButton(enabled = canMixArtist, onClick = { choose("artist") }) { Text("Artist mix") } }
                    if (canMixAlbum) item { TextButton(onClick = { choose("album") }) { Text("Album mix") } }
                    item { Text("Mood", style = MaterialTheme.typography.titleSmall) }
                    items(ProviderMixPools.moods) { label ->
                        TextButton(onClick = { choose("mood:$label") }) { Text(label) }
                    }
                    item { Text("Genre", style = MaterialTheme.typography.titleSmall) }
                    items(ProviderMixPools.genres) { label ->
                        TextButton(onClick = { choose("genre:$label") }) { Text(label) }
                    }
                }
                else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (loading) {
                        Text(if (results == null) "Finding tracks…" else "Refreshing tracks…")
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                    if (error != null) {
                        Text(error, color = MaterialTheme.colorScheme.error)
                        if (results != null) Text("Showing previous results.", style = MaterialTheme.typography.bodySmall)
                    }
                    if (!loading && error == null && results.isNullOrEmpty()) Text("No matching tracks found.")
                    if (!results.isNullOrEmpty()) LazyColumn(Modifier.heightIn(max = 300.dp)) {
                        items(results, key = { it.url }) { result ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                Column(Modifier.weight(1f)) {
                                    Text(result.title)
                                    if (result.byline.isNotBlank()) Text(result.byline, style = MaterialTheme.typography.bodySmall)
                                }
                                TextButton(onClick = { onOpen(result.url) }) { Text("Open") }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(if (loading) "Cancel" else "Close") } },
        dismissButton = {
            if (mode != null && !loading) Row {
                TextButton(onClick = { session = session.options() }) { Text("Mix options") }
                TextButton(onClick = { session = session.refresh() }) {
                    Text(if (error != null) "Retry" else "Refresh")
                }
            }
        },
    )
}
