package io.github.akaisin.musickioku

/** Metadata-only bridge to the desktop Rust recommendation ordering.
 * Providers still own candidate discovery and authorization; no network
 * requests or invented recommendations are made here.
 */
internal object NativeQueueMix {
    data class Track(val id:String,val title:String,val primaryArtist:String)
    private const val MAX_CANDIDATES=20000
    private const val MAX_POOLS=64
    private const val MAX_RESULT=1000
    private external fun mix(ids:Array<String>,titles:Array<String>,artists:Array<String>,
        ends:IntArray,focus:Boolean,out:IntArray):Int

    /** Null means unavailable or invalid input; an empty list is a valid mix.
     * Call on a worker for large metadata pools. Original objects are returned
     * by row index, preserving exact IDs and metadata.
     */
    fun order(seed:Track,pools:List<List<Track>>,artistFocus:Boolean,limit:Int):List<Track>?{
        if(limit !in 0..MAX_RESULT||pools.size>MAX_POOLS)return null
        if(pools.sumOf{it.size.toLong()}>MAX_CANDIDATES)return null
        if(!NativeCore.available)return null
        return runCatching{
            val rows=ArrayList<Track>()
            rows.add(seed)
            val ends=IntArray(pools.size)
            pools.forEachIndexed{i,pool->rows.addAll(pool);ends[i]=rows.size}
            val out=IntArray(limit)
            val count=mix(rows.map{it.id}.toTypedArray(),rows.map{it.title}.toTypedArray(),
                rows.map{it.primaryArtist}.toTypedArray(),ends,artistFocus,out)
            if(count !in 0..limit)return null
            val indices=out.take(count)
            if(indices.any{it !in 1 until rows.size}||indices.toSet().size!=indices.size)return null
            indices.map{rows[it]}
        }.getOrNull()
    }
}
