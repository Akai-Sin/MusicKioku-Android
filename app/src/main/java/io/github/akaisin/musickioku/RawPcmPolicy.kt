package io.github.akaisin.musickioku

/** Exact decoded float PCM format only. A matching Android mixer profile is
 * a capability, not proof that the DAC receives the original integer bits. */
internal object RawPcmPolicy {
    fun descriptor(rate:Int,channels:Int):PcmDescriptor? =
        if(rate in 8000..192000 && channels==2)PcmDescriptor(rate,channels,"PCM float32")else null

    fun matchingProfile(rate:Int,channels:Int,profiles:List<MixerProfile>,stereoMask:Int):MixerProfile?{
        val pcm=descriptor(rate,channels)?:return null
        return profiles.firstOrNull{it.bitPerfect&&it.layoutMask==stereoMask&&it.pcm==pcm}
    }
}
