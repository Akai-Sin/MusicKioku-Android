package io.github.akaisin.musickioku

/** Search-backed subset of desktop provider pools; no stream resolution. */
internal enum class MixProvider { YOUTUBE, SPOTIFY }
internal data class ProviderMixTrack(val id:String,val title:String,val artists:List<String>,val album:String)
internal object ProviderMixPools {
    val moods=listOf("Chill","Energy","Focus","Late Night","Melancholic","Workout","Romance","Party")
    val genres=listOf("Pop","V-Pop","Ballad","Indie","R&B","Hip-Hop","EDM","Lo-Fi","Rock","Jazz")
    data class Plan(val queries:List<String>,val artistFocus:Boolean,val limit:Int)
    private fun query(s:String)=s.trim().take(200)
    fun plan(provider:MixProvider,seed:ProviderMixTrack,mode:String):Plan?{
        val artist=seed.artists.firstOrNull()?.trim().orEmpty()
        if(mode=="artist"){
            if(artist.isBlank())return null
            return Plan(listOf(query(artist)),true,30)
        }
        val tag=when{
            mode.startsWith("mood:")->mode.removePrefix("mood:").takeIf{it in moods}
            mode.startsWith("genre:")->mode.removePrefix("genre:").takeIf{it in genres}
            else->null
        }?:return null
        val tailored=if(artist.isBlank())"$tag mix" else "$artist $tag"
        val generic=if(provider==MixProvider.YOUTUBE)"$tag songs" else "$tag mix"
        return Plan(listOf(query(tailored),query(generic)).distinct(),false,35)
    }
    /** Available subset of the desktop Spotify Similar/Smart pools.
     * Preserve desktop ordering (liked, artist, search) and result limits.
     * The official OAuth adapter does not provide seeded stations or Home.
     */
    data class SpotifyDiscovery(val query:String,val includeLiked:Boolean,val limit:Int)
    fun spotifyDiscovery(seed:ProviderMixTrack,mode:String):SpotifyDiscovery?{
        if(!validId(MixProvider.SPOTIFY,seed.id)||seed.title.isBlank())return null
        if(mode!="similar"&&mode!="ai")return null
        val artist=seed.artists.firstOrNull()?.trim().orEmpty()
        val term=if(artist.isNotBlank())artist else seed.title.trim()
        val suffix=if(artist.isNotBlank())" radio" else " mix"
        return SpotifyDiscovery(term.take(200-suffix.length)+suffix,mode=="ai",if(mode=="ai")35 else 30)
    }
    fun <T> spotifyDiscoveryPools(plan:SpotifyDiscovery,liked:()->List<T>,
        artist:()->List<T>,search:(String)->List<T>):List<List<T>>{
        require(plan.limit in listOf(30,35)&&plan.query.length in 1..200)
        val pools=mutableListOf<List<T>>()
        // Liked tracks are requested only for an explicitly selected Smart mix.
        // Stop on API failures; do not silently continue after a rate limit.
        if(plan.includeLiked)pools+=liked().take(20)
        pools+=artist().take(100)
        pools+=search(plan.query).take(10)
        return pools
    }
    fun validId(provider:MixProvider,id:String)=when(provider){
        MixProvider.YOUTUBE->id.matches(Regex("[A-Za-z0-9_-]{11}"))
        MixProvider.SPOTIFY->id.matches(Regex("[A-Za-z0-9]{22}"))
    }
    /** Preserve search-pool order, structured artist identities and provider IDs.
     * Unknown artist never satisfies artist mode. Search exceptions propagate;
     * callers must not retry auth/rate-limit failures behind the user's back.
     */
    fun collect(provider:MixProvider,seed:ProviderMixTrack,mode:String,
        search:(String)->List<ProviderMixTrack>):List<List<ProviderMixTrack>>?{
        if(!validId(provider,seed.id)||seed.title.isBlank())return null
        val plan=plan(provider,seed,mode)?:return null
        val artist=seed.artists.firstOrNull()?.trim().orEmpty()
        return plan.queries.map{q->
            search(q).asSequence().take(100).filter{
                validId(provider,it.id)&&it.title.isNotBlank()&&it.id!=seed.id&&
                    (!plan.artistFocus||it.artists.any{a->a.trim().equals(artist,ignoreCase=true)})
            }.distinctBy{it.id}.toList()
        }
    }
}
