package io.github.akaisin.musickioku

data class PcmDescriptor(val rate:Int,val channels:Int,val encoding:String) {
    val known get()=rate>0 && channels>0 && encoding.isNotBlank() && encoding!="Unknown"
    fun label():String = listOfNotNull(
        rate.takeIf{it>0}?.let{"$it Hz"},channels.takeIf{it>0}?.let{"$it ch"},
        encoding.takeIf{it.isNotBlank()&&it!="Unknown"}
    ).joinToString(" · ").ifBlank{"Unknown"}
}
data class MixerProfile(val pcm:PcmDescriptor,val bitPerfect:Boolean,val layoutMask:Int=0)
data class OutputDevice(val id:Int,val name:String,val kind:String,val usb:Boolean,
    val rates:List<Int>,val channels:List<Int>,val encodings:List<String>,val profiles:List<MixerProfile>,
    val profileStatus:String)
data class OutputSnapshot(val sdk:Int=0,val devices:List<OutputDevice> = emptyList(),
    val anticipatedIds:List<Int> = emptyList(),val routeStatus:String="Waiting for playback service.",
    val systemRate:Int=0,val systemBufferFrames:Int=0)

object AudioOutputMath {
    fun values(raw:IntArray):List<Int> = raw.filter{it>0}.distinct().sorted().take(64)
    fun exactProfiles(input:PcmDescriptor?,device:OutputDevice):List<MixerProfile> =
        if(input==null||!input.known||!device.usb)emptyList()else device.profiles.filter{
            it.bitPerfect && it.pcm.known && it.pcm==input
        }
    fun routeLabel(snapshot:OutputSnapshot):String {
        val names=snapshot.devices.filter{it.id in snapshot.anticipatedIds}.map{it.name}
        return if(names.isEmpty())snapshot.routeStatus else names.joinToString(" + ")
    }
}
