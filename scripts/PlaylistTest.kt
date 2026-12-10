package io.github.akaisin.musickioku
fun main() {
    val p = LocalPlaylist("1", "Favorites", listOf("a", "b"))
    check(Playlists.validName(" New ", listOf(p)))
    check(!Playlists.validName(" favorites ", listOf(p)))
    check(!Playlists.validName("   ", listOf(p)))
    check(!Playlists.validName("a".repeat(81), listOf(p)))
    check(!Playlists.validName("New", List(200) { p }))
    check(Playlists.add(p, "c").tracks == listOf("a", "b", "c"))
    check(Playlists.add(p, "a") == p)
    check(Playlists.add(p, "") == p)
    check(Playlists.remove(p, "a").tracks == listOf("b"))
    check(Playlists.resolve(p.copy(tracks = listOf("b", "missing", "a", "b")), setOf("a", "b")) == listOf("b", "a"))
    check(Playlists.add(p.copy(tracks = List(10000) { it.toString() }), "new").tracks.size == 10000)
    println("Local playlists: 11 checks passed")
}
