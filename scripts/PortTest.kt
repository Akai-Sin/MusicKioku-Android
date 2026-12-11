package io.github.akaisin.musickioku
import kotlin.random.Random
fun main() {
    val all = ThemeCatalog.all
    check(all.size == 30 && all.map { it.id }.distinct().size == all.size)
    check(ThemeCatalog.byId("unknown").id == "classic")
    check(ThemeCatalog.byId("classic").accent == 0xffff3048L)
    check(all.all { it.panel in 0xff000000L..0xffffffffL && it.radius in 4..28 })
    check(ThemeCatalog.byId("ytm-rs").accentFor("Spotify") == 0xff1ed760L)
    val seed = MixTrack("1", "Artist A", "Album A")
    val songs = listOf(seed, MixTrack("2", " artist a ", "Album A"), MixTrack("3", "Artist A", "Album B"), MixTrack("4", "Artist B", "Album A"), MixTrack("5", "", ""), MixTrack("2", "Artist A", "Album A"))
    check(localMix(songs, seed, "Artist", Random(1)).toSet() == setOf("2", "3"))
    check(localMix(songs, seed, "Album", Random(1)) == listOf("2"))
    check(localMix(songs, seed, "Shuffle library", Random(1)).toSet() == setOf("2", "3", "4", "5"))
    check(localMix(songs, MixTrack("5", "", ""), "Artist").isEmpty())
    check(localMix(songs, seed, "AI Mix").isEmpty())
    val named=songs.map{it.copy(title="Track "+it.id)}
    val from=seed.copy(title="Seed")
    check(desktopLocalMix(named,from,"Artist"){s,pool,limit->
        check(s==from&&limit==30&&pool.map{it.id}==listOf("2","3"))
        listOf("3","2")
    }==listOf("3","2"))
    check(desktopLocalMix(named,from,"Album"){_,pool,limit->
        check(limit==35&&pool.map{it.id}==listOf("2"))
        listOf("2")
    }==listOf("2"))
    check(desktopLocalMix(named,from,"Artist"){_,_,_->listOf("1")}==null)
    check(desktopLocalMix(named,from,"Artist"){_,_,_->listOf("2","2")}==null)
    check(desktopLocalMix(named,from,"Artist"){_,_,_->null}==null)
    check(desktopLocalMix(named,from,"AI Mix"){_,_,_->error("unsupported")}==null)
    check(desktopLocalMix(named,from.copy(artist="missing"),"Artist"){_,_,_->error("empty")}==emptyList<String>())
    println("Theme catalog, local mixes and desktop mix pool checks passed")
}
