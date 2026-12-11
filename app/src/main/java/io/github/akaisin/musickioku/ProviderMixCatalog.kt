package io.github.akaisin.musickioku

/** Invoke only for an explicitly requested metadata mix on a background worker.
 * Playback is not authorized by catalog metadata. Results retain provider IDs
 * and are suitable for official-service handoff, not direct audio URLs.
 */
internal object ProviderMixCatalog {
    fun youtube(catalog:YouTubeCatalog,seed:CatalogTrack,mode:String):List<CatalogTrack>?{
        if (!ProviderMixPools.validId(MixProvider.YOUTUBE, seed.id) || seed.title.isBlank()) return null
        if (mode == "similar") return catalog.radio(seed.id)
        val found=LinkedHashMap<String,CatalogTrack>()
        fun convert(t:CatalogTrack)=ProviderMixTrack(t.id,t.title,t.artistNames,t.album)
        val extra: (() -> List<ProviderMixTrack>)? = if (mode.startsWith("mood:") || mode.startsWith("genre:")) {
            { catalog.radio(seed.id).map { found.putIfAbsent(it.id, it); convert(it) } }
        } else null
        val chosen=collect(MixProvider.YOUTUBE,convert(seed),mode,extra){q->
            catalog.search(q).map{found.putIfAbsent(it.id,it);convert(it)}
        }?:return null
        return chosen.map{found[it]?:return null}
    }
    fun spotify(account:SpotifyAccount,seed:SpotifyTrack,mode:String):List<SpotifyTrack>?{
        val found=LinkedHashMap<String,SpotifyTrack>()
        fun convert(t:SpotifyTrack)=ProviderMixTrack(t.id,t.title,t.artistNames,t.album)
        val chosen=collect(MixProvider.SPOTIFY,convert(seed),mode){q->
            account.search(q).map{found.putIfAbsent(it.id,it);convert(it)}
        }?:return null
        return chosen.map{found[it]?:return null}
    }
    private fun collect(provider:MixProvider,seed:ProviderMixTrack,mode:String,
        radio:(()->List<ProviderMixTrack>)?=null,
        search:(String)->List<ProviderMixTrack>):List<String>?{
        val plan=ProviderMixPools.plan(provider,seed,mode)?:return null
        val searchPools=ProviderMixPools.collect(provider,seed,mode,search)?:return null
        val pools=if(radio==null) searchPools else searchPools + listOf(try {
            radio()
        } catch (failure: Exception) {
            if (searchPools.all { it.isEmpty() }) throw failure
            emptyList()
        })
        fun native(t:ProviderMixTrack)=NativeQueueMix.Track(t.id,t.title,t.artists.firstOrNull().orEmpty())
        return NativeQueueMix.order(native(seed),pools.map{it.map(::native)},plan.artistFocus,plan.limit)?.map{it.id}
    }
}
