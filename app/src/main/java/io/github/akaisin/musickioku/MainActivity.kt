package io.github.akaisin.musickioku

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.PlaybackException
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val LocalPalette = staticCompositionLocalOf { ThemeCatalog.byId("classic") }

class MainActivity : ComponentActivity() {
    private lateinit var spotify: SpotifyAccount
    private var controller by mutableStateOf<MediaController?>(null)
    private var future: com.google.common.util.concurrent.ListenableFuture<MediaController>? = null
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val store = Library(this)
        spotify = SpotifyAccount(applicationContext)
        val callback = intent?.data?.takeIf { it.scheme == "io.github.akaisin.musickioku.spotify" }
        setContent { MusicKioku(controller, store, spotify, callback != null) }
        lifecycleScope.launch(Dispatchers.IO) {
            spotify.initialize()
            callback?.let { spotify.callback(it) }
        }
        if(callback != null) setIntent(Intent(this, MainActivity::class.java))
    }
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val uri = intent.data?.takeIf { it.scheme == "io.github.akaisin.musickioku.spotify" } ?: return
        lifecycleScope.launch(Dispatchers.IO) { spotify.callback(uri) }
    }
    override fun onStart() {
        super.onStart()
        val f = MediaController.Builder(this, SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
        future = f
        f.addListener({ if (future === f) controller = runCatching { f.get() }.getOrNull() }, ContextCompat.getMainExecutor(this))
    }
    override fun onStop() {
        controller = null
        future?.let { MediaController.releaseFuture(it) }; future = null
        super.onStop()
    }
}

@Composable
private fun MusicKioku(player: MediaController?, store: Library, spotify: SpotifyAccount, spotifyCallback: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    val outputMode by OutputModeStatus.state.collectAsState()
    val effectsAvailable=outputMode.active!=OutputMode.HI_RES
    var library by remember { mutableStateOf(store.load()) }
    var playlists by remember { mutableStateOf(store.loadPlaylists()) }
    var playlistId by remember { mutableStateOf<String?>(null) }
    var playlistName by remember { mutableStateOf("") }
    var createPlaylist by remember { mutableStateOf(false) }
    var addTrack by remember { mutableStateOf<Song?>(null) }
    var deletePlaylist by remember { mutableStateOf<LocalPlaylist?>(null) }
    var workspace by rememberSaveable { mutableStateOf(if(spotifyCallback) "Spotify" else "Local") }
    var page by rememberSaveable { mutableStateOf("Home") }
    var themeId by remember { mutableStateOf(store.themeId()) }
    var themeMenu by remember { mutableStateOf(false) }
    var mixMenu by remember { mutableStateOf(false) }
    var localMixMode by rememberSaveable { mutableStateOf<String?>(null) }
    var mixRunning by remember { mutableStateOf(false) }
    var mixRevision by remember { mutableLongStateOf(0L) }
    val latestPlayer by rememberUpdatedState(player)
    var search by remember { mutableStateOf("") }
    var addUrl by remember { mutableStateOf(false) }
    var providerSource by remember { mutableStateOf<ProviderSourceRequest?>(null) }
    var showInfo by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf("") }
    var urlTitle by remember { mutableStateOf("") }
    var urlFormat by remember { mutableStateOf<DirectAudioSource.Format?>(null) }
    fun closeUrlDialog(){url="";urlTitle="";urlFormat=null;addUrl=false}
    var error by remember { mutableStateOf("") }
    var exportSource by rememberSaveable { mutableStateOf<String?>(null) }
    var exportRunning by remember { mutableStateOf(false) }
    var exportStatus by remember { mutableStateOf("") }
    var activeId by remember { mutableStateOf("") }
    var title by remember { mutableStateOf("") }
    var artist by remember { mutableStateOf("") }
    var playing by remember { mutableStateOf(false) }
    var pos by remember { mutableLongStateOf(0L) }
    var duration by remember { mutableLongStateOf(0L) }
    var buffer by remember { mutableLongStateOf(0L) }
    var streamInfo by remember { mutableStateOf("No audio format reported") }
    var shuffle by remember { mutableStateOf(false) }
    var repeat by remember { mutableIntStateOf(Player.REPEAT_MODE_OFF) }
    var queue by remember { mutableStateOf(emptyList<Song>()) }
    var queueIndex by remember { mutableIntStateOf(-1) }
    var speed by remember { mutableFloatStateOf(1f) }
    var semitones by remember { mutableIntStateOf(0) }
    var lyricRevision by remember { mutableIntStateOf(0) }
    var lyricsLoading by remember { mutableStateOf(false) }
    var lyricConsent by remember { mutableStateOf(false) }
    var lookupSong by remember { mutableStateOf<Song?>(null) }
    var lookupDuration by remember { mutableLongStateOf(0L) }
    val lyrics = remember(activeId, lyricRevision) { Lyrics.parse(store.lyrics(activeId)) }
    fun persist(value: List<Song>) { library = value; store.save(value) }
    fun persistPlaylists(value: List<LocalPlaylist>) { playlists = value; store.savePlaylists(value) }
    fun enqueue(song: Song, next: Boolean) {
        val p = player ?: return
        if (p.mediaItemCount == 0) {
            p.setMediaItem(song.item()); p.prepare(); p.play()
        } else if (next) {
            p.addMediaItem((p.currentMediaItemIndex + 1).coerceIn(0, p.mediaItemCount), song.item())
        } else p.addMediaItem(song.item())
    }
    fun queueMatches(p: MediaController): Boolean =
        p.mediaItemCount == queue.size && p.currentMediaItemIndex == queueIndex &&
            queue.indices.all { p.getMediaItemAt(it).mediaId == queue[it].uri }
    fun play(songs: List<Song>, index: Int) {
        if (songs.isEmpty() || index !in songs.indices) return
        player?.apply { setMediaItems(songs.map { it.item() }, index, 0L); prepare(); play() }
    }
    val flacDestination = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DirectAudioSource.FLAC)) { destination ->
        val source = exportSource
        exportSource = null
        if (destination != null && source != null) {
            exportRunning = true
            exportStatus = "Saving FLAC…"
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        try {
                            LosslessExport.download(java.net.URI(source), {
                                context.contentResolver.openOutputStream(destination, "wt")
                                    ?: throw java.io.IOException("Could not open the selected file.")
                            }, { ensureActive() })
                        } catch (failure: Exception) {
                            runCatching { DocumentsContract.deleteDocument(context.contentResolver, destination) }
                            throw failure
                        }
                    }
                    exportStatus = "FLAC saved."
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    exportStatus = ""
                    error = "FLAC export failed. Check the source and available storage."
                } finally {
                    exportRunning = false
                }
            }
        }
    }
    val audioPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        scope.launch {
            val imported = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri -> runCatching {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    Library.readSong(context, uri)
                }.getOrNull() }
            }
            persist((library + imported).distinctBy { it.uri })
            if (imported.size < uris.size) error = "Some files could not be imported."
            workspace = "Local"; page = "Library"
        }
    }
    val lyricTarget = remember { mutableStateOf("") }
    val lyricPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val id = lyricTarget.value
        if (uri != null && id.isNotBlank()) scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching {
                context.contentResolver.openInputStream(uri)?.use { stream ->
                    val out = java.io.ByteArrayOutputStream()
                    val chunk = ByteArray(8192)
                    while (true) {
                        val count = stream.read(chunk); if (count < 0) break
                        require(out.size() + count <= 1_048_576) { "LRC is larger than 1 MiB" }
                        out.write(chunk, 0, count)
                    }
                    out.toByteArray().toString(Charsets.UTF_8)
                } ?: throw java.io.IOException("File unavailable")
            } }
            result.onSuccess { store.saveLyrics(id,it); lyricRevision++ }.onFailure { error = it.message ?: "LRC import failed" }
        }
    }
    DisposableEffect(player) {
        fun syncQueue(p: Player) {
            queue = (0 until p.mediaItemCount).map { i -> p.getMediaItemAt(i).let {
                Song(it.mediaId, it.mediaMetadata.title?.toString().orEmpty(),
                    it.mediaMetadata.artist?.toString().orEmpty(), album = it.mediaMetadata.albumTitle?.toString().orEmpty())
            } }
            queueIndex = if (p.mediaItemCount > 0) p.currentMediaItemIndex else -1
        }
        val listener = object : Player.Listener {
            override fun onPlayerError(exception: PlaybackException) { error = exception.message ?: "Playback failed" }
            override fun onEvents(player: Player, events: Player.Events) {
                if(events.contains(Player.EVENT_TIMELINE_CHANGED)||
                    events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)||
                    events.contains(Player.EVENT_POSITION_DISCONTINUITY)||
                    events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED)||
                    events.contains(Player.EVENT_REPEAT_MODE_CHANGED))mixRevision++
                if (events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                    events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION)) syncQueue(player)
            }
        }
        player?.let { syncQueue(it); it.addListener(listener) }
        onDispose { player?.removeListener(listener) }
    }
    LaunchedEffect(player) {
        if (player == null) return@LaunchedEffect
        while (true) {
            activeId = player.currentMediaItem?.mediaId.orEmpty()
            title = player.mediaMetadata.title?.toString().orEmpty(); artist = player.mediaMetadata.artist?.toString().orEmpty()
            playing = player.isPlaying; pos = player.currentPosition.coerceAtLeast(0L)
            duration = player.duration.takeUnless { it == C.TIME_UNSET }?.coerceAtLeast(0L) ?: 0L
            buffer = player.bufferedPosition.coerceAtLeast(0L)
            shuffle = player.shuffleModeEnabled; repeat = player.repeatMode
            val format = player.currentTracks.groups.asSequence().filter { it.type == C.TRACK_TYPE_AUDIO }
                .flatMap { group -> (0 until group.length).asSequence().filter { group.isTrackSelected(it) }.map { group.getTrackFormat(it) } }.firstOrNull()
            streamInfo = format?.let { f -> listOfNotNull(f.sampleMimeType, f.codecs,
                f.sampleRate.takeIf { it > 0 }?.let { "${it} Hz" },
                f.channelCount.takeIf { it > 0 }?.let { "$it channels" },
                f.bitrate.takeIf { it > 0 }?.let { "${it / 1000} kbps (reported)" },
                when(f.pcmEncoding) {
                    C.ENCODING_PCM_16BIT -> "PCM 16-bit"
                    C.ENCODING_PCM_24BIT -> "PCM 24-bit"
                    C.ENCODING_PCM_32BIT -> "PCM 32-bit"
                    C.ENCODING_PCM_FLOAT -> "PCM float"
                    else -> null
                }).distinct().joinToString(" · ") } ?: "No audio format reported"
            queueIndex = if (player.mediaItemCount > 0) player.currentMediaItemIndex else -1
            speed = player.playbackParameters.speed
            semitones = kotlin.math.round(12.0 * kotlin.math.log2(player.playbackParameters.pitch.toDouble())).toInt().coerceIn(-12,12)

            
            delay(300)
        }
    }
    val palette = ThemeCatalog.byId(themeId)
    val Black = Color(palette.background)
    val Panel = Color(palette.panel)
    val Muted = Color(palette.muted)
    val accent = Color(palette.accentFor(workspace))
    val selected = library.firstOrNull { it.uri == activeId }
    val filtered = library.filter { (page != "Liked songs" || it.liked) && (search.isBlank() || "${it.title} ${it.artist} ${it.album}".contains(search, true)) }
    val nav = listOf("Home", "Library", "Liked songs", "Playlists", "Up Next", "Now Playing", "Settings")
    CompositionLocalProvider(LocalPalette provides palette) {
    MaterialTheme(colorScheme = darkColorScheme(primary = accent, background = Black, surface = Panel, surfaceVariant = Panel, onSurface = Color.White, onSurfaceVariant = Muted)) {
        Surface(Modifier.fillMaxSize(), color = Black) {
            BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
            val desktopLayout = maxWidth >= 700.dp
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal=16.dp, vertical=8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("MusicKioku", fontSize = 23.sp, fontWeight = FontWeight.Bold, modifier=Modifier.weight(1f))
                    TextButton(onClick = { page = "Settings" }) { Text("Settings") }
                }
                Row(Modifier.padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                    listOf("YouTube", "Spotify", "Local").forEach { source ->
                        FilterChip(selected=workspace==source, onClick={workspace=source; page="Home"; search=""}, label={Text(source)})
                    }
                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                    val wide = maxWidth >= 700.dp
                    Row(Modifier.fillMaxSize()) {
                        if (wide) Column(Modifier.width(190.dp).fillMaxHeight().padding(12.dp)) {
                            nav.forEach { n -> TextButton(onClick={page=n; search=""}, modifier=Modifier.fillMaxWidth()) { Text(n, color=if(page==n)Color.White else Muted) } }
                        }
                        Column(Modifier.weight(1f).fillMaxHeight().padding(horizontal = 16.dp, vertical=8.dp)) {
                            when(page) {
                                "Settings" -> LazyColumn(verticalArrangement=Arrangement.spacedBy(12.dp)) {
                                    item { Heading("Settings") }
                                    item {
                                        Text("Appearance", fontWeight=FontWeight.Bold)
                                        Box {
                                            OutlinedButton(onClick={themeMenu=true}) { Text(palette.name) }
                                            DropdownMenu(expanded=themeMenu,onDismissRequest={themeMenu=false},modifier=Modifier.heightIn(max=420.dp)) {
                                                ThemeCatalog.all.forEach { choice ->
                                                    DropdownMenuItem(text={Text(choice.name)},onClick={themeId=choice.id;store.saveTheme(choice.id);themeMenu=false})
                                                }
                                            }
                                        }
                                        Text("Desktop preset palettes only; artwork effects and theme animations are not ported.",color=Muted)
                                    }
                                    item { Text("Playback", fontWeight=FontWeight.Bold); Text("Speed  ${"%.2f".format(speed)}×", color=Muted); Slider(value=speed, onValueChange={speed=it; player?.setPlaybackParameters(PlaybackParameters(it, NativeCore.pitchRatio(semitones)))}, valueRange=0.5f..2f,enabled=effectsAvailable) }
                                    item { Text("Pitch  $semitones semitones", color=Muted); Slider(value=semitones.toFloat(), onValueChange={semitones=it.toInt(); player?.setPlaybackParameters(PlaybackParameters(speed, NativeCore.pitchRatio(semitones)))}, valueRange=-12f..12f, steps=23,enabled=effectsAvailable) }
                                    if(effectsAvailable){
                                        item { EqualizerSettings() }
                                        item { DspControls() }
                                        item { CrossfadeControls() }
                                    }else item{Text("EQ, DSP and Crossfade are bypassed in Hi-Res mode; saved settings are retained.",color=Muted)}
                                    item { AudioOutputControls() }
                                    item { ExtensionPreviewPanel() }
                                    item { Text("Rust core: ${if(NativeCore.available) "loaded" else "unavailable — native effects bypassed"}",color=Muted) }
                                    item { Text("YouTube guest metadata search is experimental. Native online playback, native Spotify playback, extensions and lossless routing are not yet available. Local AutoMix is experimental.",color=Muted) }
                                }
                                "Now Playing" -> {
                                    Heading("Now Playing")
                                    Text(title.ifBlank { "No song selected" }, fontSize=22.sp,fontWeight=FontWeight.Bold)
                                    Text(artist,color=Muted)
                                    DesktopSpectrum(playing,effectsAvailable)
                                    TextButton(onClick={showInfo=true}, enabled=activeId.isNotBlank()){Text("Song Info")}
                                    Row { TextButton(enabled=activeId.isNotBlank(),onClick={lyricTarget.value=activeId; lyricPicker.launch(arrayOf("*/*"))}){Text("Import LRC")}; TextButton(enabled=selected!=null,onClick={persist(library.map{if(it.uri==activeId)it.copy(liked=!it.liked)else it})}){Text(if(selected?.liked==true)"♥ Liked" else "♡ Like")} }
                                    TextButton(
                                        enabled = activeId.isNotBlank() && artist.isNotBlank() && title.isNotBlank() && duration > 0 && !lyricsLoading,
                                        onClick = {
                                            val currentPlayer = player
                                            val id = currentPlayer?.currentMediaItem?.mediaId
                                            if (currentPlayer != null && !id.isNullOrBlank()) {
                                                lookupSong = Song(id, currentPlayer.mediaMetadata.title?.toString().orEmpty(),
                                                    currentPlayer.mediaMetadata.artist?.toString().orEmpty(),
                                                    album = currentPlayer.mediaMetadata.albumTitle?.toString().orEmpty())
                                                lookupDuration = currentPlayer.duration
                                                lyricConsent = true
                                            }
                                        }) { Text(if (lyricsLoading) "Finding lyrics…" else "Find synced lyrics (LRCLIB)") }
                                    val current = Lyrics.active(lyrics,pos)
                                    if(lyrics.isEmpty()) Box(Modifier.weight(1f).fillMaxWidth().background(Brush.verticalGradient(listOf(Panel,Black)),RoundedCornerShape(16.dp)),contentAlignment=Alignment.Center){Text("♫\nNo synced lyrics",color=Muted)}
                                    else {
                                        val listState=rememberLazyListState()
                                        LaunchedEffect(current){if(current>=0)listState.animateScrollToItem(current)}
                                        LazyColumn(Modifier.weight(1f), state=listState,verticalArrangement=Arrangement.spacedBy(18.dp)) {
                                            itemsIndexed(lyrics){i,line->Text(line.text, fontSize=26.sp, fontWeight=FontWeight.Bold,color=if(i==current)Color.White else Muted,modifier=Modifier.clickable{player?.seekTo(line.ms)})}
                                        }
                                    }
                                }
                                "Playlists" -> {
                                    if (workspace != "Local") {
                                        key(workspace,page){OnlineWorkspace(workspace,page,spotify,onSource={providerSource=it})}
                                    } else {
                                        val playlist = playlists.firstOrNull { it.id == playlistId }
                                        if (playlist == null) {
                                            Heading("Playlists")
                                            TextButton(onClick={ playlistName=""; createPlaylist=true }) { Text("+ Create playlist") }
                                            if (playlists.isEmpty()) Text("Create a playlist, then add songs from your library.",color=Muted)
                                            LazyColumn {
                                                itemsIndexed(playlists) { _, item ->
                                                    Row(Modifier.fillMaxWidth().clickable { playlistId=item.id }.padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically) {
                                                        Column(Modifier.weight(1f)) {
                                                            Text(item.name,fontWeight=FontWeight.SemiBold)
                                                            Text("${item.tracks.size} tracks",color=Muted,fontSize=12.sp)
                                                        }
                                                        TextButton(onClick={deletePlaylist=item}) { Text("Delete") }
                                                    }
                                                }
                                            }
                                        } else {
                                            val byId = remember(library) { library.associateBy { it.uri } }
                                            val tracks = remember(playlist, byId) { Playlists.resolve(playlist,byId.keys).mapNotNull { byId[it] } }
                                            TextButton(onClick={playlistId=null}) { Text("‹ All playlists") }
                                            Heading(playlist.name)
                                            Row {
                                                Button(enabled=tracks.isNotEmpty() && player!=null,onClick={play(tracks,0)}) { Text("Play") }
                                                TextButton(enabled=tracks.isNotEmpty() && player!=null,onClick={play(tracks.shuffled(),0)}) { Text("Shuffle") }
                                            }
                                            if (tracks.isEmpty()) Text("No available tracks. Add songs from Library.",color=Muted)
                                            LazyColumn {
                                                itemsIndexed(tracks) { index, song ->
                                                    SongRow(song,song.uri==activeId,{play(tracks,index)},{
                                                        persistPlaylists(playlists.map { if(it.id==playlist.id) Playlists.remove(it,song.uri) else it })
                                                    })
                                                }
                                            }
                                        }
                                    }
                                }
                                "Up Next" -> {
                                    Heading("Up Next")
                                    Box {
                                        OutlinedButton(onClick={mixMenu=true},enabled=workspace=="Local" && player!=null && queueIndex in queue.indices&&!mixRunning){Text(if(mixRunning)"Mixing…" else "Local mix")}
                                        DropdownMenu(expanded=mixMenu,onDismissRequest={mixMenu=false}) {
                                            val modes=listOfNotNull(localMixMode?.let { "Refresh $it" to it }) +
                                                listOf("Artist", "Album", "Shuffle library").map { it to it }
                                            modes.forEach { (label,mode) ->
                                                DropdownMenuItem(text={Text(label)},onClick={
                                                    mixMenu=false
                                                    localMixMode=mode
                                                    player?.let { p ->
                                                        // Read the live current item; UI polling may be behind.
                                                        val now=p.currentMediaItemIndex
                                                        val seed=library.firstOrNull{it.uri==p.currentMediaItem?.mediaId}
                                                        if(seed!=null && now in 0 until p.mediaItemCount&&!mixRunning){
                                                            // Native shuffle can reorder the timeline when disabled.
                                                            // Do not mutate a stale index or silently toggle shuffle.
                                                            if(p.shuffleModeEnabled){
                                                                error="Turn off shuffle before replacing Up Next."
                                                            }else if(p.mediaItemCount>20000||!p.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)){
                                                                error="Queue mix unavailable for this queue."
                                                            }else{
                                                                val revision=mixRevision
                                                                val snapshot=library.toList()
                                                                val timeline=List(p.mediaItemCount){p.getMediaItemAt(it)}
                                                                mixRunning=true
                                                                scope.launch{
                                                                    try{
                                                                        val ids=withContext(Dispatchers.Default){
                                                                            val tracks=snapshot.map{MixTrack(it.uri,it.artist,it.album,it.title)}
                                                                            val from=MixTrack(seed.uri,seed.artist,seed.album,seed.title)
                                                                            if(mode=="Shuffle library")localMix(tracks,from,mode)
                                                                            else desktopLocalMix(tracks,from,mode){s,pool,limit->
                                                                                fun native(t:MixTrack)=NativeQueueMix.Track(t.id,t.title,t.artist)
                                                                                NativeQueueMix.order(native(s),listOf(pool.map(::native)),true,limit)?.map{it.id}
                                                                            }
                                                                        }
                                                                        if(latestPlayer!==p||!p.isConnected||revision!=mixRevision||
                                                                            library!=snapshot||p.shuffleModeEnabled||
                                                                            p.currentMediaItemIndex!=now||p.mediaItemCount!=timeline.size||
                                                                            timeline.indices.any{p.getMediaItemAt(it)!=timeline[it]}||
                                                                            !p.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)){
                                                                            error="Queue changed; mix discarded."
                                                                        }else if(ids==null){
                                                                            error="Native queue mix unavailable; queue unchanged."
                                                                        }else if(ids.isEmpty()){
                                                                            error="No matching tracks in your local library."
                                                                        }else{
                                                                            val byId=snapshot.associateBy{it.uri}
                                                                            val replacement=ids.mapNotNull{byId[it]?.item()}
                                                                            if(replacement.size==ids.size){
                                                                                p.replaceMediaItems(now+1,timeline.size,replacement)
                                                                            }
                                                                        }
                                                                    }catch(e:CancellationException){throw e}
                                                                    catch(_:Exception){error="Queue mix failed; please retry."}
                                                                    finally{mixRunning=false}
                                                                }
                                                            }
                                                        }
                                                    }
                                                })
                                            }
                                        }
                                    }
                                    if(queue.isEmpty()) Text("Queue is empty",color=Muted)
                                    LazyColumn {
                                        itemsIndexed(queue){ i,s ->
                                            SongRow(s, i==queueIndex,
                                                { player?.let { if(queueMatches(it)){ it.seekToDefaultPosition(i); if(it.playbackState==Player.STATE_IDLE)it.prepare();it.play() } } },
                                                if(i!=queueIndex) {{ player?.let { if(queueMatches(it))it.removeMediaItem(i) } }} else null,
                                                extra = {
                                                    if (i > queueIndex) {
                                                        Column {
                                                            TextButton(enabled=i>queueIndex+1,onClick={
                                                                player?.let { if(queueMatches(it) && i>it.currentMediaItemIndex+1) it.moveMediaItem(i,i-1) }
                                                            },contentPadding=PaddingValues(0.dp),modifier=Modifier.width(36.dp)){Text("↑")}
                                                            TextButton(enabled=i<queue.lastIndex,onClick={
                                                                player?.let { if(queueMatches(it) && i<it.mediaItemCount-1) it.moveMediaItem(i,i+1) }
                                                            },contentPadding=PaddingValues(0.dp),modifier=Modifier.width(36.dp)){Text("↓")}
                                                        }
                                                    }
                                                })
                                        }
                                    }
                                }
                                else -> {
                                    Heading(if(workspace=="Local") page else "$workspace $page")
                                    if(workspace!="Local") {
                                        key(workspace, page) { OnlineWorkspace(workspace, page, spotify,onSource={providerSource=it}) }
                                    } else {
                                        OutlinedTextField(search,{search=it},placeholder={Text("Search songs, artists, albums")},singleLine=true,modifier=Modifier.fillMaxWidth())
                                        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){ TextButton(onClick={audioPicker.launch(arrayOf("audio/*"))}){Text("+ Import audio")};TextButton(onClick={addUrl=true}){Text("+ HTTPS audio")}}
                                        TextButton(onClick={playlistId=null;page="Playlists"}) { Text("Playlists") }
                                        if (exportStatus.isNotEmpty()) Text(exportStatus, color=Muted)
                                        if(filtered.isEmpty()) Text("No songs. Import audio to begin.",color=Muted)
                                        LazyColumn {
                                            itemsIndexed(filtered, key={_,s->s.uri}) { i,s ->
                                                SongRow(s, s.uri==activeId, {play(filtered,i)},
                                                    {persist(library.map{if(it.uri==s.uri)it.copy(liked=!it.liked)else it})},
                                                    if(s.liked)"♥" else "♡",
                                                    extra={
                                                        var expanded by remember { mutableStateOf(false) }
                                                        Box {
                                                            TextButton(onClick={expanded=true},contentPadding=PaddingValues(0.dp),modifier=Modifier.width(40.dp)){Text("⋯")}
                                                            DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}) {
                                                                DropdownMenuItem(text={Text("Play next")},enabled=player!=null,onClick={expanded=false;enqueue(s,true)})
                                                                DropdownMenuItem(text={Text("Add to queue")},enabled=player!=null,onClick={expanded=false;enqueue(s,false)})
                                                                DropdownMenuItem(text={Text("Add to playlist")},onClick={expanded=false;addTrack=s})
                                                                if (DirectAudioSource.mime(s.uri, s.mimeType) == DirectAudioSource.FLAC) {
                                                                    DropdownMenuItem(text={Text("Save FLAC copy")},enabled=!exportRunning && exportSource == null,onClick={
                                                                        expanded=false
                                                                        exportSource=s.uri
                                                                        val title=s.title.map { if (it.isLetterOrDigit() || it in " -_.") it else '_' }.joinToString("").trim().take(80)
                                                                        flacDestination.launch(title.ifBlank { "MusicKioku" } + ".flac")
                                                                    })
                                                                }
                                                            }
                                                        }
                                                    })
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                HorizontalDivider(color=Panel)
                val progress = if(duration>0)(pos.toFloat()/duration).coerceIn(0f,1f)else 0f
                Slider(value=progress,onValueChange={if(duration>0)player?.seekTo((duration*it).toLong())},enabled=duration>0,modifier=Modifier.fillMaxWidth().height(25.dp).padding(horizontal=12.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f).clickable{page="Now Playing"}) { Text(title.ifBlank{"No track"},maxLines=1,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Bold);Text(artist.ifBlank{"${formatTime(pos)} / ${formatTime(duration)}"},color=Muted,maxLines=1) }
                    TextButton(onClick={player?.seekToPreviousMediaItem()}, enabled=player!=null){Text("|◀")}
                    Button(onClick={
                        player?.let { p ->
                            if(p.playWhenReady) p.pause()
                            else {
                                if(p.playbackState==Player.STATE_IDLE) p.prepare()
                                if(p.playbackState==Player.STATE_ENDED) p.seekToDefaultPosition()
                                p.play()
                            }
                        }
                    }, enabled=player!=null && queue.isNotEmpty(),contentPadding=PaddingValues(9.dp)){Text(if(playing)"Ⅱ" else "▶")}
                    TextButton(onClick={player?.seekToNextMediaItem()}, enabled=player!=null){Text("▶|")}
                }
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.Center) {
                    TextButton(onClick={player?.shuffleModeEnabled = !shuffle}) { Text("Shuffle",color=if(shuffle)accent else Muted) }
                    TextButton(onClick={player?.repeatMode=(repeat+1)%3}){Text(when(repeat){1->"Repeat 1";2->"Repeat all";else->"Repeat off"})}
                    TextButton(onClick={page="Up Next"}){Text("Queue")}
                    if(desktopLayout) Text("${formatTime(buffer)} buffered",modifier=Modifier.align(Alignment.CenterVertically),fontSize=10.sp,color=Muted)
                }
                if (!desktopLayout) NavigationBar(containerColor=Panel) {
                    listOf("Home" to "⌂", "Library" to "▤", "Now Playing" to "♫", "Liked songs" to "♡").forEach { (n, glyph) -> NavigationBarItem(selected=page==n,onClick={page=n;search=""},icon={Text(glyph,fontSize=20.sp)},label={Text(n,fontSize=10.sp)}) }
                }
            }
        }
        }
        if (createPlaylist) AlertDialog(
            onDismissRequest={createPlaylist=false},title={Text("Create playlist")},
            text={OutlinedTextField(playlistName,{playlistName=it.take(80)},label={Text("Name")},singleLine=true)},
            confirmButton={TextButton(enabled=Playlists.validName(playlistName,playlists),onClick={
                val item=LocalPlaylist(java.util.UUID.randomUUID().toString(),playlistName.trim())
                persistPlaylists(playlists+item)
                playlistId=item.id; page="Playlists"; createPlaylist=false
            }){Text("Create")}},
            dismissButton={TextButton(onClick={createPlaylist=false}){Text("Cancel")}})
        addTrack?.let { song ->
            AlertDialog(onDismissRequest={addTrack=null},title={Text("Add to playlist")},text={
                if(playlists.isEmpty()) Text("No playlists yet. Create one in Library → Playlists.")
                else LazyColumn(Modifier.heightIn(max=360.dp)) {
                    itemsIndexed(playlists){_,item->
                        TextButton(enabled=song.uri !in item.tracks && item.tracks.size<10000,onClick={
                            persistPlaylists(playlists.map{if(it.id==item.id)Playlists.add(it,song.uri)else it})
                            addTrack=null
                        }){Text(item.name + if(song.uri in item.tracks) " ✓" else "")}
                    }
                }
            },confirmButton={TextButton(onClick={addTrack=null}){Text("Close")}})
        }
        deletePlaylist?.let { item ->
            AlertDialog(onDismissRequest={deletePlaylist=null},title={Text("Delete playlist?")},
                text={Text("Remove ${item.name}? Audio files and library tracks are not deleted.")},
                confirmButton={TextButton(onClick={
                    persistPlaylists(playlists.filterNot{it.id==item.id})
                    if(playlistId==item.id)playlistId=null
                    deletePlaylist=null
                }){Text("Delete")}},
                dismissButton={TextButton(onClick={deletePlaylist=null}){Text("Cancel")}})
        }
        if (lyricConsent) AlertDialog(
            onDismissRequest = { lyricConsent = false; lookupSong = null },
            title = { Text("Find synced lyrics") },
            text = { Text("Send the track title, artist, album and duration to LRCLIB over HTTPS? Existing lyrics are replaced only if a valid synced result is found.") },
            confirmButton = { TextButton(onClick = {
                val song = lookupSong
                val requestedDuration = lookupDuration
                lyricConsent = false; lookupSong = null
                if (song != null && !lyricsLoading) {
                    lyricsLoading = true
                    scope.launch {
                        try {
                            val result = withContext(Dispatchers.IO) {
                                OnlineLyrics.fetch(song.title, song.artist, song.album, requestedDuration)
                            }
                            store.saveLyrics(song.uri, result)
                            lyricRevision++
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = e.message ?: "Lyrics lookup failed."
                        } finally { lyricsLoading = false }
                    }
                }
            }) { Text("Find lyrics") } },
            dismissButton = { TextButton(onClick = { lyricConsent = false; lookupSong = null }) { Text("Cancel") } }
        )
        if(showInfo) AlertDialog(onDismissRequest={showInfo=false},title={Text("Song Info")},text={Column(Modifier.heightIn(max=480.dp).verticalScroll(rememberScrollState())) { Text(title);Text(streamInfo,color=Muted);AudioOutputSummary();Text("Buffered position: ${formatTime(buffer)} / ${formatTime(duration)}");if(duration>0){val buffered=(buffer.toFloat()/duration).coerceIn(0f,1f);LinearProgressIndicator(progress={buffered},modifier=Modifier.fillMaxWidth().padding(vertical=8.dp));Text("${(buffered*100).toInt()}% of track buffered",color=Muted)};Text("Reported media format is not proof of bit-perfect hardware output.",color=Muted) }},confirmButton={TextButton(onClick={showInfo=false}){Text("Close")}})
        providerSource?.let{request->
            var bound by remember(request.key){mutableStateOf(store.providerSource(request.key))}
            ProviderSourceDialog(request,library,bound,player!=null,
                onPlay={song->
                    val current=ProviderSourceResolver.resolve(song.uri,library,Song::uri,Song::mimeType)
                    if(current!=null&&player!=null){
                        store.setProviderSource(request.key,current.uri)
                        providerSource=null
                        play(listOf(current),0)
                    }
                },
                onForget={store.setProviderSource(request.key,null);bound=null},
                onDismiss={providerSource=null})
        }
        if(addUrl) AlertDialog(
            onDismissRequest={closeUrlDialog()},
            title={Text("Add direct audio URL")},
            text={
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedTextField(url,{url=it},label={Text("HTTPS media URL")},singleLine=true)
                    OutlinedTextField(urlTitle,{urlTitle=it},label={Text("Title")},singleLine=true)
                    Text("Source format")
                    (listOf(null) + DirectAudioSource.Format.entries).forEach { format ->
                        Row(verticalAlignment=Alignment.CenterVertically){
                            RadioButton(selected=urlFormat==format,onClick={urlFormat=format})
                            Text(format?.label ?: "Automatic (Media3)",Modifier.clickable{urlFormat=format})
                        }
                    }
                    if (urlFormat in listOf(DirectAudioSource.Format.FLAC, DirectAudioSource.Format.OPUS)) {
                        Text("Native DSP requires HTTPS byte ranges and a strong ETag.",color=Muted)
                    }
                    Text("Only direct media URLs you are authorized to access. Do not include private credentials.",color=Muted)
                }
            },
            confirmButton={
                TextButton(onClick={
                    val value=url.trim()
                    if(!DirectAudioSource.validHttps(value)){
                        error="Enter a valid HTTPS media URL without embedded credentials or fragments."
                    }else{
                        val declared=urlFormat?.mime
                        val existing=library.firstOrNull{it.uri==value}
                        if(existing!=null){
                            // Preserve likes, artist, album, playlist IDs and lyrics.
                            persist(library.map{if(it.uri==value)
                                it.copy(title=urlTitle.trim().ifBlank{it.title},mimeType=declared) else it})
                        }else{
                            val name=urlTitle.trim().ifBlank{Uri.parse(value).lastPathSegment?:"Audio"}
                            persist(library+Song(value,name,mimeType=declared))
                        }
                        closeUrlDialog()
                    }
                }){Text("Add / Update")}
            },
            dismissButton={TextButton(onClick={closeUrlDialog()}){Text("Cancel")}}
        )
        if(error.isNotBlank()) AlertDialog(onDismissRequest={error=""},title={Text("MusicKioku")},text={Text(error)},confirmButton={TextButton(onClick={error=""}){Text("OK")}})
    }
    }
}

@Composable private fun Heading(value:String){Text(value,fontSize=27.sp,fontWeight=FontWeight.Bold,modifier=Modifier.padding(vertical=12.dp))}
@Composable private fun SongRow(song:Song,active:Boolean,play:()->Unit,action:(()->Unit)?=null,actionLabel:String="Remove",extra: (@Composable () -> Unit)? = null) {
    val palette=LocalPalette.current
    val Panel=Color(palette.panel)
    val Muted=Color(palette.muted)
    val Green=MaterialTheme.colorScheme.primary
    Row(Modifier.fillMaxWidth().clickable(onClick=play).padding(vertical=5.dp),verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.size(48.dp).background(Panel,RoundedCornerShape(palette.radius.dp)),contentAlignment=Alignment.Center){Text(if(active) "▶" else "♫",color=if(active)Green else Muted)}
        Column(Modifier.weight(1f).padding(horizontal=12.dp)){Text(song.title,fontWeight=FontWeight.SemiBold,maxLines=1,overflow=TextOverflow.Ellipsis);Text(listOf(song.artist,song.album).filter{it.isNotBlank()}.joinToString(" · "),color=Muted,maxLines=1,overflow=TextOverflow.Ellipsis)}
        if(action!=null)TextButton(onClick=action){Text(actionLabel)}
        extra?.invoke()
    }
}
private fun formatTime(ms:Long):String { val s=ms/1000;return "%d:%02d".format(s/60,s%60) }
