package io.github.akaisin.musickioku

/** Shared policy for the local Rust transport, not a file-extension whitelist. */
internal object SourceCompatibility {
    private val localAuthorities=setOf("media","com.android.providers.media.documents",
        "com.android.externalstorage.documents")
    fun localCandidate(scheme:String?,authority:String?):Boolean =
        scheme=="content"&&authority in localAuthorities

    data class Format(val durationMs:Long,val sampleRate:Int,val channels:Int)
    fun format(values:LongArray):Format? {
        if(values.size!=3||values[0] !in 1L..43200000L||values[1] !in 8000L..192000L||values[2] !in 1L..8L)return null
        return Format(values[0],values[1].toInt(),values[2].toInt())
    }
    enum class Backend { RUST_LOCAL, MEDIA3 }
    /** Never select native for an unprobed source, a mixed/remote queue or Hi-Res.
     * A failed Rust attempt remains on Media3 until a new playback request. */
    fun choose(nativeAvailable:Boolean,dspMode:Boolean,allLocal:Boolean,
        current:Format?,positionMs:Long,nativeFailed:Boolean):Backend =
        if(nativeAvailable&&dspMode&&allLocal&&!nativeFailed&&current!=null&&
            positionMs>=0&&positionMs<current.durationMs)Backend.RUST_LOCAL else Backend.MEDIA3
}
