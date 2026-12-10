package io.github.akaisin.musickioku

/** A raw session must never silently ignore attenuation or force a USB route. */
internal object RawServicePolicy {
    fun candidate(api:Int,hiRes:Boolean,balanced:Boolean,preload:Boolean,volume:Float,selectedId:Int?):Boolean =
        api>=34&&hiRes&&balanced&&!preload&&volume==1f&&selectedId!=null&&selectedId>0
    fun source(rate:Int,channels:Int,duration:Long,at:Long,exactProfile:Boolean):Boolean =
        rate in 8000..192000&&channels==2&&duration in 1L..43200000L&&at>=0&&at<duration&&exactProfile
    fun sameSelection(active:Int?,requested:Int?):Boolean =
        active!=null&&active>0&&active==requested
}
