package io.github.akaisin.musickioku

/** Predict only ordinary stereo PCM in the current Media3 1.5.1 Hi-Res path.
 * No promise that the hardware stream will use this format. */
object UsbMixerPolicy {
    fun expectedPcm(input:PcmDescriptor?,hasChannelMapping:Boolean):PcmDescriptor? {
        if(input==null||hasChannelMapping||input.channels!=2||input.rate !in 8000..384000)return null
        val encoding=when(input.encoding){
            "PCM 16-bit"->"PCM 16-bit"
            "PCM 24-bit packed","PCM 32-bit","PCM float32"->"PCM float32"
            else->return null
        }
        return input.copy(encoding=encoding)
    }
    fun matchingDefault(expected:PcmDescriptor?,profiles:List<MixerProfile>,stereoMask:Int):MixerProfile? {
        if(expected==null)return null
        return profiles.firstOrNull{!it.bitPerfect&&it.pcm==expected&&it.layoutMask==stereoMask}
    }
    fun eligibleRoute(selectedId:Int?,anticipatedIds:List<Int>,connectedUsbIds:List<Int>):Boolean =
        selectedId!=null && anticipatedIds.distinct().singleOrNull()==selectedId && selectedId in connectedUsbIds
}
