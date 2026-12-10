package io.github.akaisin.musickioku

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

object EqualizerStatus {
    private val mutable=MutableStateFlow(EqStatus())
    val state=mutable.asStateFlow()
    internal fun publish(value:EqStatus){mutable.value=value}
}
class EqSettings(context:Context){
    internal val prefs=context.applicationContext.getSharedPreferences("audio_eq",Context.MODE_PRIVATE)
    fun load()=EqConfig(prefs.getBoolean("enabled",false),EqualizerCurves.decode(prefs.getString("gains",null)),prefs.getBoolean("no_clip",true))
    fun save(value:EqConfig){
        prefs.edit().putBoolean("enabled",value.enabled).putBoolean("no_clip",value.noClip)
            .putString("gains",EqualizerCurves.normalize(value.gains).joinToString(",")).apply()
    }
}
