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

internal data class ProviderMixResult(val title: String, val byline: String, val url: String)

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
    var mode by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<ProviderMixResult>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(mode) {
        val selected = mode ?: return@LaunchedEffect
        try {
            results = withContext(Dispatchers.IO) { load(selected) }
            if (results == null) error = "This mix is unavailable."
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "The provider could not load this mix."
        } finally {
            loading = false
        }
    }

    fun choose(next: String) {
        results = null
        error = null
        loading = true
        mode = next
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
                loading -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Finding tracks…")
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                error != null -> Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                results.isNullOrEmpty() -> Text("No matching tracks found.")
                else -> LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(results.orEmpty(), key = { it.url }) { result ->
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
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(if (loading) "Cancel" else "Close") } },
        dismissButton = {
            if (mode != null && !loading) TextButton(onClick = { mode = null }) { Text("Mix options") }
        },
    )
}
