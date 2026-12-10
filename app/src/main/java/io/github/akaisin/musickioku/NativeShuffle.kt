package io.github.akaisin.musickioku

internal object NativeShuffle{
    external fun order(artists:Array<String>,albums:Array<String>,out:IntArray):Boolean
}
