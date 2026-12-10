package io.github.akaisin.musickioku

data class LocalPlaylist(val id: String, val name: String, val tracks: List<String> = emptyList())

object Playlists {
    fun validName(name: String, existing: List<LocalPlaylist>): Boolean {
        val value = name.trim()
        return value.isNotEmpty() && value.length <= 80 && existing.size < 200 &&
            existing.none { it.name.equals(value, ignoreCase = true) }
    }

    fun add(playlist: LocalPlaylist, track: String): LocalPlaylist =
        if (track.isBlank() || track in playlist.tracks || playlist.tracks.size >= 10000) playlist
        else playlist.copy(tracks = playlist.tracks + track)

    fun remove(playlist: LocalPlaylist, track: String): LocalPlaylist =
        playlist.copy(tracks = playlist.tracks.filterNot { it == track })

    fun resolve(playlist: LocalPlaylist, available: Set<String>): List<String> =
        playlist.tracks.distinct().filter { it in available }
}
