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
    println("Provider mix query, artist identity, pool boundary and failure checks passed")
}
