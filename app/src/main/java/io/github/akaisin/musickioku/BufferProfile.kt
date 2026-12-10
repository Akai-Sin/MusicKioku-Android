package io.github.akaisin.musickioku

/** Media3 load-control targets, not a hard memory limit or hardware buffer. */
enum class BufferProfile(val label:String,val minMs:Int,val maxMs:Int,val startMs:Int,val rebufferMs:Int,val targetMiB:Int){
    RESPONSIVE("Responsive",12000,30000,1000,2000,16),
    BALANCED("Balanced",50000,50000,2500,5000,32),
    DEEP("Deep buffer",60000,120000,4000,8000,64);
    val targetBytes:Int get()=targetMiB*1024*1024
    companion object{
        fun parse(value:String?)=entries.firstOrNull{it.name==value}?:BALANCED
    }
}
data class PlaybackOutputConfig(val mode:OutputMode,val buffer:BufferProfile)
data class AudioTrackReport(val format:PcmDescriptor,val channelMask:Int,val bufferBytes:Int,
    val offload:Boolean,val tunneling:Boolean)
data class AudioTrackStats(val track:AudioTrackReport?=null,val underruns:Int=0,
    val lastUnderrunMs:Long?=null,val lastFeedGapMs:Long?=null)
object AudioTrackMath {
    fun bufferMs(report:AudioTrackReport):Long? {
        val pcm=report.format
        val bytesPerSample=when(pcm.encoding){
            "PCM 8-bit"->1
            "PCM 16-bit"->2
            "PCM 24-bit packed"->3
            "PCM 32-bit","PCM float32"->4
            else->return null
        }
        if(report.offload||report.tunneling||pcm.rate !in 8000..384000||pcm.channels !in 1..32||report.bufferBytes<=0)return null
        return report.bufferBytes.toLong()*1000/(pcm.rate.toLong()*pcm.channels*bytesPerSample)
    }
    fun underrun(state:AudioTrackStats,bufferMs:Long,feedMs:Long)=state.copy(
        underruns=(state.underruns.toLong()+1).coerceAtMost(Int.MAX_VALUE.toLong()).toInt(),
        lastUnderrunMs=bufferMs.takeIf{it>=0},lastFeedGapMs=feedMs.takeIf{it>=0})
    fun recommended(profile:BufferProfile,underruns:Int):BufferProfile? =
        if(underruns>=3 && profile!=BufferProfile.DEEP)BufferProfile.DEEP else null
}
