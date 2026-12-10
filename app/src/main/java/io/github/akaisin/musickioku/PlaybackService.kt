package io.github.akaisin.musickioku

import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.common.audio.AudioProcessor
import android.content.Context
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

@androidx.media3.common.util.UnstableApi
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private lateinit var stateStore: PlaybackStateStore
    private lateinit var equalizer: SessionEqualizer
    private lateinit var dsp: MusicDspProcessor
    private lateinit var analysisTap: MixAnalysisTap
    private val primaryBass = BassSwapProcessor()
    private lateinit var outputMonitor: AudioOutputMonitor
    private var crossfade: LocalCrossfade? = null
    private val handler = Handler(Looper.getMainLooper())
    private var lastState: ResumeState? = null
    private val checkpoint = object : Runnable {
        override fun run() {
            session?.player?.let { player ->
                save(player)
                (player as? ExoPlayer)?.let { equalizer.refresh(it.audioSessionId) }
                outputMonitor.refresh()
            }
            handler.postDelayed(this, 5000L)
        }
    }

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) {
            if(events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) || events.contains(Player.EVENT_POSITION_DISCONTINUITY)) analysisTap.invalidate()
            if (events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                events.contains(Player.EVENT_POSITION_DISCONTINUITY) ||
                events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED) ||
                events.contains(Player.EVENT_PLAYBACK_PARAMETERS_CHANGED) ||
                events.contains(Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED) ||
                events.contains(Player.EVENT_REPEAT_MODE_CHANGED)) save(player)
        }
    }

    override fun onCreate() {
        super.onCreate()
        stateStore = PlaybackStateStore(this)
        outputMonitor = AudioOutputMonitor(this)
        equalizer = SessionEqualizer(this)
        analysisTap = MixAnalysisTap(this)
        dsp = MusicDspProcessor(this,analysisTap)
        val renderers = object : DefaultRenderersFactory(this) {
            override fun buildAudioSink(context: Context, enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean): AudioSink =
                ReportingAudioSink(DefaultAudioSink.Builder(context)
                    .setEnableFloatOutput(false)
                    .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                    .setAudioProcessors(arrayOf<AudioProcessor>(dsp,primaryBass))
                    .build())
        }
        val player = ExoPlayer.Builder(this, renderers).build().apply {
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            setHandleAudioBecomingNoisy(true)
        }
        // Restore only items still present in the user-owned library. Do not auto-play
        // or open a network stream just because the service was recreated.
        val library = Library(this).load().associateBy { it.uri }
        stateStore.load()?.let { old ->
            ResumeQueue.restore(old, library.keys)?.let { restored ->
                val items = restored.ids.mapNotNull { library[it]?.item() }
                if (items.isNotEmpty()) {
                    player.setMediaItems(items, restored.index, restored.positionMs)
                    player.playbackParameters = PlaybackParameters(restored.speed, restored.pitch)
                    player.shuffleModeEnabled = restored.shuffle
                    player.repeatMode = restored.repeat
                    player.playWhenReady = false
                }
            }
        }
        val intent = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        session = MediaSession.Builder(this, player).setSessionActivity(intent).build()
        player.addListener(listener)
        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) { equalizer.refresh(audioSessionId) }
        })
        equalizer.refresh(player.audioSessionId)
        crossfade = LocalCrossfade(this, player, analysisTap, primaryBass)
        handler.postDelayed(checkpoint, 5000L)
    }

    private fun save(player: Player) {
        val count = player.mediaItemCount
        val index = player.currentMediaItemIndex
        val next = if (index in 0 until count) {
            val start = (index - ResumeQueue.LIMIT / 4).coerceAtLeast(0)
                .coerceAtMost((count - ResumeQueue.LIMIT).coerceAtLeast(0))
            val ids = (start until minOf(start + ResumeQueue.LIMIT, count))
                .map { player.getMediaItemAt(it).mediaId }
            ResumeQueue.capture(ids, index - start, player.currentPosition,
                player.playbackParameters.speed, player.playbackParameters.pitch,
                player.shuffleModeEnabled, player.repeatMode)
        } else null
        if (next != lastState) {
            stateStore.save(next)
            lastState = next
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        handler.removeCallbacks(checkpoint)
        crossfade?.close()
        crossfade = null
        equalizer.close()
        session?.let {
            val player=it.player
            player.removeListener(listener)
            save(player)
            it.release()
            player.release()
            dsp.close()
            analysisTap.close()
        }
        outputMonitor.close()
        session = null
        super.onDestroy()
    }
}
