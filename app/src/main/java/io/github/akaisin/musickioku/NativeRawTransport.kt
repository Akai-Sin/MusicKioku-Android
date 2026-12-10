package io.github.akaisin.musickioku

/** Internal worker-confined decoder transport. Not selected by PlaybackService
 * yet; RawAudioTrackOutput provides the guarded sink. Caller owns audio focus, exclusive sink ownership and a validated SAF
 * descriptor. Query sampleRate before creating an exact-format stereo sink.
 * Samples are decoded f32, not an assertion of integer or hardware bit-perfect. */
internal object NativeRawTransport {
    external fun openLocal(fd:Int,start:Long,len:Long,atMs:Long):Long
    external fun sampleRate():Int
    external fun positionMs():Long
    external fun read(out:FloatArray):Int
    external fun close()
}
