package io.github.akaisin.musickioku

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

class OutputModeSettings(context:Context){
    internal val prefs=context.applicationContext.getSharedPreferences("audio_output_mode",Context.MODE_PRIVATE)
    fun load()=OutputMode.parse(prefs.getString("mode",null))
    fun save(mode:OutputMode){prefs.edit().putString("mode",mode.name).apply()}
    fun buffer()=BufferProfile.parse(prefs.getString("buffer_profile",null))
    fun saveBuffer(profile:BufferProfile){prefs.edit().putString("buffer_profile",profile.name).apply()}
}
object OutputModeStatus {
    private val mutable=MutableStateFlow(OutputModeState())
    val state=mutable.asStateFlow()
    internal fun publish(s:OutputModeState){mutable.value=s}
}
