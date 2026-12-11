package io.github.akaisin.musickioku

fun main(){
    val p=ProviderMixPools
    val y=MixProvider.YOUTUBE
    val s=MixProvider.SPOTIFY
    val seed=ProviderMixTrack("abcdefghijk","Seed",listOf("Artist, Inc.","Guest"),"Album")
    check(p.plan(y,seed,"artist")==ProviderMixPools.Plan(listOf("Artist, Inc."),true,30))
    check(p.plan(y,seed,"mood:Chill")==ProviderMixPools.Plan(listOf("Artist, Inc. Chill","Chill songs"),false,35))
    check(p.plan(s,seed,"genre:Jazz")==ProviderMixPools.Plan(listOf("Artist, Inc. Jazz","Jazz mix"),false,35))
    check(p.plan(s,seed.copy(artists=emptyList()),"mood:Focus")?.queries==listOf("Focus mix"))
    check(p.plan(y,seed,"album")==null&&p.plan(y,seed,"ai")==null&&p.plan(y,seed,"similar")==null)
    check(p.plan(y,seed,"genre:invalid")==null)
    check(p.plan(y,seed.copy(artists=emptyList()),"artist")==null)
    val good=ProviderMixTrack("12345678901","Other",listOf("Collaborator","artist, inc."),"")
    val wrong=good.copy(id="12345678902",artists=listOf("Artist"))
    val unknown=good.copy(id="12345678903",artists=emptyList())
    val cross=good.copy(id="1234567890123456789012")
    var calls=0
    val pool=p.collect(y,seed,"artist"){q->
        calls++;check(q=="Artist, Inc.")
        listOf(seed,good,good,wrong,unknown,cross,good.copy(id="12345678904",title=""))
    }
    check(pool==listOf(listOf(good))&&calls==1)
    check(p.collect(y,seed,"genre:Jazz"){listOf(good,wrong)}==listOf(listOf(good,wrong),listOf(good,wrong)))
    check(p.collect(s,seed,"artist"){error("invalid provider seed must not search")}==null)
    check(p.collect(y,seed,"ai"){error("unsupported must not search")}==null)
    check(runCatching{p.collect(y,seed,"mood:Focus"){error("HTTP 429")}}.isFailure)
    val spotifySeed=seed.copy(id="1234567890123456789012")
    val similar=p.spotifyDiscovery(spotifySeed,"similar")!!
    val smart=p.spotifyDiscovery(spotifySeed,"ai")!!
    check(similar==ProviderMixPools.SpotifyDiscovery("Artist, Inc. radio",false,30))
    check(smart==ProviderMixPools.SpotifyDiscovery("Artist, Inc. radio",true,35))
    check(p.spotifyDiscovery(seed,"similar")==null)
    check(p.spotifyDiscovery(spotifySeed,"album")==null)
    val noArtist=spotifySeed.copy(artists=emptyList(),title="X".repeat(500))
    val long=p.spotifyDiscovery(noArtist,"similar")!!
    check(long.query.length==200&&long.query.endsWith(" mix"))
    val trace=mutableListOf<String>()
    check(p.spotifyDiscoveryPools(similar,{error("Similar must not read likes")},
        {trace+="artist";listOf(1)},{q->trace+=q;listOf(2)})==listOf(listOf(1),listOf(2)))
    check(trace==listOf("artist",similar.query))
    trace.clear()
    check(p.spotifyDiscoveryPools(smart,{trace+="liked";(1..40).toList()},
        {trace+="artist";(1..150).toList()},{trace+="search";(1..20).toList()})
        .map{it.size}==listOf(20,100,10))
    check(trace==listOf("liked","artist","search"))
    trace.clear()
    check(runCatching{p.spotifyDiscoveryPools(smart,{error("HTTP 429")},
        {trace+="artist";listOf(1)},{trace+="search";listOf(2)})}.isFailure)
    check(trace.isEmpty())
    println("Provider mix query, artist identity, Spotify discovery and failure checks passed")
}
