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
