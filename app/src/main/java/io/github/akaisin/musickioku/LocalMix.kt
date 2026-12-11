package io.github.akaisin.musickioku

import kotlin.random.Random

data class MixTrack(val id: String, val artist: String, val album: String, val title: String = "")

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

/** Existing local artist/album pools, ordered by the original PC mixer.
 * The callback is injected so the selection/identity policy is JVM-testable.
 * A failed native call must not change the live queue.
 */
internal fun desktopLocalMix(library:List<MixTrack>,seed:MixTrack,mode:String,
    order:(MixTrack,List<MixTrack>,Int)->List<String>?):List<String>?{
    val limit=when(mode){"Artist"->30;"Album"->35;else->return null}
    fun same(a:String,b:String)=a.isNotBlank()&&b.isNotBlank()&&a.trim().equals(b.trim(),ignoreCase=true)
    val pool=library.asSequence().filter{
        it.id.isNotBlank()&&it.id!=seed.id&&it.title.isNotBlank()&&same(it.artist,seed.artist)&&
            (mode!="Album"||same(it.album,seed.album))
    }.distinctBy{it.id}.toList()
    if(pool.isEmpty())return emptyList()
    if(pool.size>20000)return null
    val ids=order(seed,pool,limit)?:return null
    val allowed=pool.mapTo(HashSet()){it.id}
    return ids.takeIf{it.size<=limit&&it.toSet().size==it.size&&it.all{ id->id in allowed}}
}
