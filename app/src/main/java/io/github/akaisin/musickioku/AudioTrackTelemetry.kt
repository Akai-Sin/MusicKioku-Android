package io.github.akaisin.musickioku

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

object AudioTrackStatus{
    private val mutable=MutableStateFlow(AudioTrackStats())
    val state=mutable.asStateFlow()
    internal fun publish(value:AudioTrackStats){mutable.value=value}
}

/** One listener for the current primary player only. Report AudioTrack creation
 * parameters, not the negotiated hardware/DAC format. Runs on app looper. */
@UnstableApi
class AudioTrackTelemetry:AnalyticsListener{
    private var closed=false
    private var current:AudioSink.AudioTrackConfig?=null
    private var stats=AudioTrackStats()
    init{AudioTrackStatus.publish(stats)}
    override fun onAudioTrackInitialized(eventTime:AnalyticsListener.EventTime,audioTrackConfig:AudioSink.AudioTrackConfig){
        if(closed)return
        current=audioTrackConfig
        val c=audioTrackConfig
        stats=stats.copy(track=AudioTrackReport(PcmDescriptor(c.sampleRate,
            Integer.bitCount(c.channelConfig),pcmEncoding(c.encoding)),c.channelConfig,c.bufferSize,c.offload,c.tunneling))
        AudioTrackStatus.publish(stats)
    }
    override fun onAudioTrackReleased(eventTime:AnalyticsListener.EventTime,audioTrackConfig:AudioSink.AudioTrackConfig){
        if(closed || current!=audioTrackConfig)return
        current=null;stats=stats.copy(track=null);AudioTrackStatus.publish(stats)
    }
    override fun onAudioUnderrun(eventTime:AnalyticsListener.EventTime,bufferSize:Int,bufferSizeMs:Long,elapsedSinceLastFeedMs:Long){
        if(closed)return
        stats=AudioTrackMath.underrun(stats,bufferSizeMs,elapsedSinceLastFeedMs)
        AudioTrackStatus.publish(stats)
    }
    fun close(){
        closed=true;current=null;AudioTrackStatus.publish(AudioTrackStats())
    }
}
