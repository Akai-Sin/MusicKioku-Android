package io.github.akaisin.musickioku

/** Invoke only for an explicitly requested metadata mix on a background worker.
 * Playback is not authorized by catalog metadata. Results retain provider IDs
 * and are suitable for official-service handoff, not direct audio URLs.
 */
internal object ProviderMixCatalog {
    fun youtube(catalog:YouTubeCatalog,seed:CatalogTrack,mode:String):List<CatalogTrack>?{
        if (!ProviderMixPools.validId(MixProvider.YOUTUBE, seed.id) || seed.title.isBlank()) return null
        if (mode == "similar") return catalog.radio(seed.id)
        if (mode in setOf("artist", "album", "ai")) return youtubeBrowseMix(catalog, seed, mode)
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

    private fun youtubeBrowseMix(catalog: YouTubeCatalog, seed: CatalogTrack, mode: String): List<CatalogTrack>? {
        val pools = mutableListOf<List<CatalogTrack>>()
        var failure: Exception? = null
        fun <T> attempt(load: () -> T): T? = try {
            load()
        } catch (error: Exception) {
            if (failure == null) failure = error
            null
        }

        if (mode == "ai") {
            attempt { catalog.radio(seed.id) }?.let(pools::add)
            attempt { catalog.home().shelves.asSequence().flatMap { it.tracks.asSequence() }
                .distinctBy(CatalogTrack::id).take(100).toList() }?.let(pools::add)
            seed.artistNames.firstOrNull()?.trim()?.take(200)?.takeIf(String::isNotBlank)?.let { artist ->
                attempt { catalog.search(artist) }?.let(pools::add)
            }
        } else if (mode == "album") {
            val id = seed.albumId ?: return null
            attempt { catalog.album(id) }?.let { album ->
                val index = album.indexOfFirst { it.id == seed.id }
                pools += if (index < 0) album else album.drop(index + 1) + album.take(index)
            }
            attempt { catalog.radio(seed.id) }?.let(pools::add)
        } else {
            seed.artistId?.let { id -> attempt { catalog.artist(id) } }?.let { page ->
                page.radioId?.let { radio -> attempt { catalog.radio(seed.id, radio) } }?.let(pools::add)
                pools += page.tracks
            }
            val artist = seed.artistNames.firstOrNull()?.trim().orEmpty()
            if (artist.isNotBlank()) attempt { catalog.search(artist.take(200)).filter { candidate ->
                candidate.artistNames.any { it.trim().equals(artist, ignoreCase = true) }
            } }?.let(pools::add)
            if (pools.isEmpty()) attempt { catalog.radio(seed.id) }?.let(pools::add)
        }

        if (pools.all(List<CatalogTrack>::isEmpty)) failure?.let { throw it }
        val byId = pools.asSequence().flatten().distinctBy { it.id }.associateBy { it.id }
        fun native(t: CatalogTrack) = NativeQueueMix.Track(t.id, t.title, t.artistNames.firstOrNull().orEmpty())
        val limit = if (mode == "artist") 30 else 35
        return NativeQueueMix.order(native(seed), pools.map { it.map(::native) }, mode != "ai", limit)
            ?.map { byId[it.id] ?: return null }
    }
    fun spotify(account:SpotifyAccount,seed:SpotifyTrack,mode:String):List<SpotifyTrack>?{
        if (!ProviderMixPools.validId(MixProvider.SPOTIFY, seed.id) || seed.title.isBlank()) return null
        if (mode == "artist" || mode == "album") return spotifyBrowseMix(account, seed, mode)
        if (mode == "similar" || mode == "ai") return spotifyDiscoveryMix(account, seed, mode)
        val found=LinkedHashMap<String,SpotifyTrack>()
        fun convert(t:SpotifyTrack)=ProviderMixTrack(t.id,t.title,t.artistNames,t.album)
        val chosen=collect(MixProvider.SPOTIFY,convert(seed),mode){q->
            account.search(q).map{found.putIfAbsent(it.id,it);convert(it)}
        }?:return null
        return chosen.map{found[it]?:return null}
    }

    private fun spotifyDiscoveryMix(account:SpotifyAccount,seed:SpotifyTrack,mode:String):List<SpotifyTrack>? =
        synchronized(account){
            val plan=ProviderMixPools.spotifyDiscovery(
                ProviderMixTrack(seed.id,seed.title,seed.artistNames,seed.album),mode)?:return@synchronized null
            // Keep the same account for every pool; existing synchronized API
            // methods are reentrant. No new scope or private web endpoint.
            val pools=ProviderMixPools.spotifyDiscoveryPools(plan,
                liked={account.liked()},
                artist={seed.artistId?.let{account.latestArtistAlbum(it)}
                    ?.let{account.albumTracks(it)}.orEmpty()},
                search={account.search(it)})
                .map{pool->pool.filter{SpotifyParser.validId(it.id)&&it.id!=seed.id&&it.title.isNotBlank()}}
            val byId=pools.asSequence().flatten().distinctBy{it.id}.associateBy{it.id}
            fun native(t:SpotifyTrack)=NativeQueueMix.Track(t.id,t.title,t.artistNames.firstOrNull().orEmpty())
            NativeQueueMix.order(native(seed),pools.map{it.map(::native)},false,plan.limit)
                ?.map{byId[it.id]?:return@synchronized null}
        }

    private fun spotifyBrowseMix(account: SpotifyAccount, seed: SpotifyTrack, mode: String): List<SpotifyTrack>? {
        val pools = mutableListOf<List<SpotifyTrack>>()
        if (mode == "album") {
            val id = seed.albumId ?: return null
            val album = account.albumTracks(SpotifyParser.AlbumRef(id, seed.album))
            val index = album.indexOfFirst { it.id == seed.id }
            pools += if (index < 0) album else album.drop(index + 1) + album.take(index)
        }

        // Spotify Development Mode no longer exposes artist top tracks.
        // Use the artist's authorized album shelf and the existing search adapter.
        var artistFailure: Exception? = null
        seed.artistId?.let { id ->
            try {
                account.latestArtistAlbum(id, excludedAlbumId = seed.albumId.takeIf { mode == "album" })
                    ?.let { pools += account.albumTracks(it) }
            } catch (failure: Exception) {
                if (failure is SpotifyRequestException && failure.statusCode in listOf(401, 429)) throw failure
                artistFailure = failure
            }
        }
        val artist = seed.artistNames.firstOrNull()?.trim().orEmpty()
        if (mode == "artist" && artist.isNotBlank()) {
            try {
                pools += account.search(artist.take(200)).filter { candidate ->
                    candidate.artistNames.any { it.trim().equals(artist, ignoreCase = true) }
                }
            } catch (failure: Exception) {
                if (artistFailure == null) artistFailure = failure
            }
        }
        if (pools.all(List<SpotifyTrack>::isEmpty)) artistFailure?.let { throw it }
        val byId = pools.asSequence().flatten().distinctBy { it.id }.associateBy { it.id }
        fun native(t: SpotifyTrack) = NativeQueueMix.Track(t.id, t.title, t.artistNames.firstOrNull().orEmpty())
        val limit = if (mode == "album") 35 else 30
        return NativeQueueMix.order(native(seed), pools.map { it.map(::native) }, true, limit)
            ?.map { byId[it.id] ?: return null }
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
