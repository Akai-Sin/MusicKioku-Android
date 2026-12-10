package io.github.akaisin.musickioku
fun main(){
    check(BufferProfile.parse(null)==BufferProfile.BALANCED)
    check(BufferProfile.parse("unknown")==BufferProfile.BALANCED)
    check(BufferProfile.parse("DEEP")==BufferProfile.DEEP)
    BufferProfile.entries.forEach{p->
        check(p.minMs<=p.maxMs && p.startMs<=p.minMs && p.rebufferMs<=p.minMs)
        check(p.targetBytes in 16*1024*1024..64*1024*1024)
    }
    val cd=AudioTrackReport(PcmDescriptor(48000,2,"PCM 16-bit"),12,19200,false,false)
    check(AudioTrackMath.bufferMs(cd)==100L)
    check(AudioTrackMath.bufferMs(cd.copy(format=cd.format.copy(encoding="PCM float32")))==50L)
    check(AudioTrackMath.bufferMs(cd.copy(offload=true))==null)
    check(AudioTrackMath.bufferMs(cd.copy(tunneling=true))==null)
    check(AudioTrackMath.bufferMs(cd.copy(format=cd.format.copy(rate=0)))==null)
    check(AudioTrackMath.bufferMs(cd.copy(format=cd.format.copy(encoding="AAC")))==null)
    check(AudioTrackMath.bufferMs(cd.copy(bufferBytes=0))==null)
    val s=AudioTrackMath.underrun(AudioTrackStats(track=cd),100,200)
    check(s.underruns==1 && s.track==cd && s.lastUnderrunMs==100L && s.lastFeedGapMs==200L)
    val bad=AudioTrackMath.underrun(s.copy(underruns=Int.MAX_VALUE),-1,-1)
    check(bad.underruns==Int.MAX_VALUE && bad.lastUnderrunMs==null && bad.lastFeedGapMs==null)
    check(AudioTrackMath.recommended(BufferProfile.RESPONSIVE,2)==null)
    check(AudioTrackMath.recommended(BufferProfile.BALANCED,3)==BufferProfile.DEEP)
    check(AudioTrackMath.recommended(BufferProfile.DEEP,100)==null)
    println("Buffer profiles and AudioTrack telemetry: policy checks passed")
}
