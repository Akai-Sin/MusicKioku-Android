package io.github.akaisin.musickioku

fun main(){
    val p=SourceCompatibility
    check(p.localCandidate("content","media"))
    check(p.localCandidate("content","com.android.externalstorage.documents"))
    check(p.localCandidate("content","com.android.providers.media.documents"))
    check(!p.localCandidate("content","com.google.android.apps.docs.storage"))
    check(!p.localCandidate("https","media"))
    check(!p.localCandidate("file",null))
    check(!p.localCandidate("content",null))
    val format=p.format(longArrayOf(10000,48000,2))!!
    check(format.durationMs==10000L&&format.sampleRate==48000&&format.channels==2)
    for(v in listOf(longArrayOf(),longArrayOf(0,48000,2),longArrayOf(10000,0,2),
        longArrayOf(10000,48000,9),longArrayOf(43200001,48000,2),longArrayOf(10000,Long.MAX_VALUE,2)))check(p.format(v)==null)
    val rust=SourceCompatibility.Backend.RUST_LOCAL
    val legacy=SourceCompatibility.Backend.MEDIA3
    check(p.choose(true,true,true,format,0,false)==rust)
    check(p.choose(true,true,true,format,9999,false)==rust)
    check(p.choose(false,true,true,format,0,false)==legacy)
    check(p.choose(true,false,true,format,0,false)==legacy)
    check(p.choose(true,true,false,format,0,false)==legacy)
    check(p.choose(true,true,true,null,0,false)==legacy)
    check(p.choose(true,true,true,format,10000,false)==legacy)
    check(p.choose(true,true,true,format,-1,false)==legacy)
    check(p.choose(true,true,true,format,0,true)==legacy)
    println("Source compatibility: URI, format bounds, backend and failure policy passed")
}
