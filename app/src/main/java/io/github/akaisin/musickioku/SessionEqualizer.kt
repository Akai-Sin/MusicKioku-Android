package io.github.akaisin.musickioku

import android.content.Context
import android.content.SharedPreferences
import android.media.audiofx.AudioEffect
import android.media.audiofx.Equalizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Shared only within the app process. No global output session (session 0). */
object EqualizerStatus {
    private val mutable = MutableStateFlow(EqStatus())
    val state = mutable.asStateFlow()
    internal fun publish(value: EqStatus) { mutable.value = value }
}
class EqSettings(context: Context) {
    internal val prefs = context.applicationContext.getSharedPreferences("audio_eq",Context.MODE_PRIVATE)
    fun load(): EqConfig = EqConfig(prefs.getBoolean("enabled",false),EqualizerCurves.decode(prefs.getString("gains",null)))
    fun save(value: EqConfig) {
        prefs.edit().putBoolean("enabled",value.enabled)
            .putString("gains",EqualizerCurves.normalize(value.gains).joinToString(",")).apply()
    }
}

/** Owned by PlaybackService, used exclusively on its application/main looper. */
class SessionEqualizer(context: Context) {
    private val settings = EqSettings(context)
    private var effect: Equalizer? = null
    private var sessionId = 0
    private var applied: EqConfig? = null
    private var bypass=false
    fun setBypass(value:Boolean){
        if(bypass==value)return
        bypass=value;applied=null
        refresh(sessionId,true)
    }
    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        refresh(sessionId, force = true)
    }
    init { settings.prefs.registerOnSharedPreferenceChangeListener(listener) }

    fun refresh(id: Int, force: Boolean = false) {
        if (id != sessionId) {
            releaseEffect()
            sessionId = id
            applied = null
        }
        if(bypass){
            releaseEffect()
            EqualizerStatus.publish(EqStatus("Bypassed in Hi-Res mode."))
            return
        }
        val config = settings.load()
        if (!force && config == applied) return
        applied = config
        if (!config.enabled || config.gains.all { it == 0f }) {
            releaseEffect()
            EqualizerStatus.publish(EqStatus(if(config.enabled) "Flat — EQ bypassed." else "Equalizer disabled."))
            return
        }
        if (id <= 0) {
            EqualizerStatus.publish(EqStatus("Waiting for an audio session."))
            return
        }
        try {
            val eq = effect ?: Equalizer(0,id).also { effect=it }
            if (!eq.hasControl()) {
                releaseEffect()
                EqualizerStatus.publish(EqStatus("Equalizer unavailable: another effect has control."))
                return
            }
            val count = eq.numberOfBands.toInt()
            require(count in 1..128)
            val range = eq.bandLevelRange
            require(range.size >= 2)
            val centers = List(count){eq.getCenterFreq(it.toShort())/1000.0}
            val levels = EqualizerCurves.deviceLevels(config.gains,centers,range[0].toInt(),range[1].toInt())
            levels.forEachIndexed { index,level -> eq.setBandLevel(index.toShort(),level.toShort()) }
            check(eq.setEnabled(true)==AudioEffect.SUCCESS && eq.enabled) { "Effect rejected by device." }
            EqualizerStatus.publish(EqStatus("Active — mapped to $count device bands.",true,count))
            eq.setControlStatusListener { _, hasControl ->
                if (!hasControl && effect === eq) {
                    EqualizerStatus.publish(EqStatus("Equalizer control lost."))
                    applied=null
                }
            }
        } catch (_: Exception) {
            releaseEffect()
            EqualizerStatus.publish(EqStatus("Equalizer not supported on this session/device."))
        }
    }
    private fun releaseEffect() {
        effect?.let { eq ->
            runCatching { eq.setControlStatusListener(null) }
            runCatching { eq.setEnabled(false) }
            runCatching { eq.release() }
        }
        effect=null
    }
    fun close() {
        settings.prefs.unregisterOnSharedPreferenceChangeListener(listener)
        releaseEffect()
        EqualizerStatus.publish(EqStatus("Waiting for playback session."))
    }
}
