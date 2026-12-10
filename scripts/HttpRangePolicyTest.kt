package io.github.akaisin.musickioku

fun main(){
    val tag="\"revision-1\""
    val r=HttpRangePolicy.Range(65536,327679,1000000)
    val header="bytes 65536-327679/1000000"
    check(HttpRangePolicy.parse(header)==r)
    check(HttpRangePolicy.valid(206,header,null,262144,tag,r,tag))
    check(HttpRangePolicy.valid(206,header,"identity",-1,tag,r,tag))
    for(s in listOf(null,"bytes */1000000","bytes 2-1/3","bytes 0-3/3","bytes 0-262144/1000000","bytes 0-0/2147483649","bytes 0-0/9999999999999999999","bytes 0-0/*","bytes -1-0/3","bytes 0-0/1, bytes 1-1/2"))check(HttpRangePolicy.parse(s)==null)
    for(s in listOf(200,301,403,416,500))check(!HttpRangePolicy.valid(s,header,null,262144,tag,r,tag))
    check(!HttpRangePolicy.valid(206,header,"gzip",262144,tag,r,tag))
    check(!HttpRangePolicy.valid(206,header,null,262143,tag,r,tag))
    check(!HttpRangePolicy.valid(206,header,null,262144,"\"revision-2\"",r,tag))
    check(!HttpRangePolicy.valid(206,"bytes 65536-327679/1000001",null,262144,tag,r,tag))
    for(s in listOf(null,"W/\"weak\"","unquoted","\"a\nb\"","\"a\"b\""))check(HttpRangePolicy.strongTag(s)==null)
    check(HttpRangePolicy.strongTag(tag)==tag)
    check(HttpRangePolicy.retryable(408)&&HttpRangePolicy.retryable(429)&&HttpRangePolicy.retryable(503))
    check(!HttpRangePolicy.retryable(403)&&!HttpRangePolicy.retryable(416))
    check((1..6).map(HttpRangePolicy::delayMs)==listOf(400L,1600L,3600L,6400L,10000L,14400L))
    println("HTTP range: exact response, stable ETag, bounds and desktop retry backoff passed")
}
