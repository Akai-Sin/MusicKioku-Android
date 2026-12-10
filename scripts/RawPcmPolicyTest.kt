package io.github.akaisin.musickioku

fun main(){
    val pcm=RawPcmPolicy.descriptor(44100,2)!!
    check(pcm==PcmDescriptor(44100,2,"PCM float32"))
    check(RawPcmPolicy.descriptor(192000,2)!=null)
    check(RawPcmPolicy.descriptor(384000,2)==null)
    check(RawPcmPolicy.descriptor(44100,1)==null)
    val exact=MixerProfile(pcm,true,12)
    val normal=exact.copy(bitPerfect=false)
    val otherRate=exact.copy(pcm=pcm.copy(rate=48000))
    val integer=exact.copy(pcm=pcm.copy(encoding="PCM 24-bit packed"))
    val otherMask=exact.copy(layoutMask=3)
    val wrong=listOf(normal,otherRate,integer,otherMask)
    check(RawPcmPolicy.matchingProfile(44100,2,wrong,12)==null)
    check(RawPcmPolicy.matchingProfile(44100,2,wrong+exact,12)==exact)
    check(RawPcmPolicy.matchingProfile(48000,2,listOf(exact),12)==null)
    check(RawPcmPolicy.matchingProfile(44100,1,listOf(exact),12)==null)
    println("Raw PCM: 8 exact-format and profile checks passed")
}
