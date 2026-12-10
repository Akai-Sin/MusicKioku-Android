package io.github.akaisin.musickioku

import kotlin.random.Random

data class MixTrack(val id: String, val artist: String, val album: String)

/** Local-only queue generation; no remote recommendations or AI claims. */
fun localMix(library: List<MixTrack>, seed: MixTrack, mode: String, random: Random = Random.Default): List<String> {
    fun same(a: String, b: String) = a.isNotBlank() && b.isNotBlank() && a.trim().equals(b.trim(), ignoreCase = true)
    return library.asSequence().filter { it.id != seed.id && it.id.isNotBlank() }.filter {
        when (mode) {
            "Artist" -> same(it.artist, seed.artist)
            "Album" -> same(it.album, seed.album) && same(it.artist, seed.artist)
            "Shuffle library" -> true
            else -> false
        }
    }.map { it.id }.distinct().toList().shuffled(random)
}
