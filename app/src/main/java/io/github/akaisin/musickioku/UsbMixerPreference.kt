package io.github.akaisin.musickioku

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class UsbMixerRequestState(val requestedId:Int?=null,val accepted:String?=null,
    val message:String="System mixer preference (no override).")

/** A session-only selection: Android device IDs are not stable across reconnections. */
object UsbMixerStatus {
    private val requestMutable=MutableStateFlow<Int?>(null)
    val request=requestMutable.asStateFlow()
    private val statusMutable=MutableStateFlow(UsbMixerRequestState())
    val state=statusMutable.asStateFlow()
    fun select(id:Int?){requestMutable.value=id}
    internal fun publish(message:String,accepted:String?=null){
        statusMutable.value=UsbMixerRequestState(requestMutable.value,accepted,message)
    }
}

@UnstableApi
class UsbMixerPreference(context:Context){
    private val manager=context.applicationContext.getSystemService(AudioManager::class.java)
    private val attrs=AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private var closed=false
    // Keep API-34 types inside the guarded implementation.
    private val api=if(Build.VERSION.SDK_INT>=34 && manager!=null)Api34(manager,attrs)else null

    @Synchronized
    fun configure(input:Format,outputChannels:IntArray?){
        if(closed)return
        val impl=api
        if(impl==null){UsbMixerStatus.publish("USB mixer preference requires Android 14+.");return}
        val selected=UsbMixerStatus.request.value
        val descriptor=if(input.sampleMimeType=="audio/raw")PcmDescriptor(
            input.sampleRate,input.channelCount,pcmEncoding(input.pcmEncoding))else null
        val expected=UsbMixerPolicy.expectedPcm(descriptor,outputChannels!=null)
        impl.configure(selected,expected)
    }

    /** Revoke owned preferences when selection or anticipated route changes.
     * Do not force routing or modify somebody else's preference. */
    @Synchronized
    fun reconcile(){
        if(closed)return
        val impl=api
        if(impl==null){
            UsbMixerStatus.publish(if(UsbMixerStatus.request.value==null)"System mixer preference (no override)." else "USB mixer preference requires Android 14+.")
        }else impl.reconcile(UsbMixerStatus.request.value)
    }
    @Synchronized
    fun clear(){
        if(closed)return
        if(api?.clearOwned()!=false)UsbMixerStatus.publish(
            if(UsbMixerStatus.request.value==null)"System mixer preference (no override)." else "Waiting for next Hi-Res audio configuration.")
    }
    @Synchronized
    fun close(){
        clear()
        closed=true
        UsbMixerStatus.select(null)
        if(api?.hasOwned()!=true)UsbMixerStatus.publish("System mixer preference (no override).")
    }

    @RequiresApi(34)
    private class Api34(private val manager:AudioManager,private val attrs:AudioAttributes){
        private var ownedDevice:AudioDeviceInfo?=null
        private var ownedProfile:android.media.AudioMixerAttributes?=null
        private var ownedLabel:String?=null
        private fun devices()=manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter{
            it.type==AudioDeviceInfo.TYPE_USB_DEVICE||it.type==AudioDeviceInfo.TYPE_USB_HEADSET||
                it.type==AudioDeviceInfo.TYPE_USB_ACCESSORY
        }
        private fun route()=manager.getAudioDevicesForAttributes(attrs).map{it.id}
        fun hasOwned()=ownedDevice!=null

        fun clearOwned():Boolean{
            val device=ownedDevice?:return true
            val profile=ownedProfile
            val result=runCatching{
                // If the route disconnected, Android removes its preferred mixer attributes.
                if(devices().none{it.id==device.id})true
                else if(manager.getPreferredMixerAttributes(attrs,device)!=profile)true
                else manager.clearPreferredMixerAttributes(attrs,device)
            }.getOrDefault(false)
            if(result){ownedDevice=null;ownedProfile=null;ownedLabel=null}
            else UsbMixerStatus.publish("Could not clear USB mixer request; disconnect DAC or retry.",ownedLabel)
            return result
        }
        fun reconcile(selected:Int?){
            try{
                val devices=devices()
                val ids=devices.map{it.id}
                if(selected!=null&&selected !in ids){
                    val cleared=clearOwned()
                    UsbMixerStatus.select(null)
                    if(cleared)UsbMixerStatus.publish("Selected USB DAC disconnected; system route restored.")
                    return
                }
                val valid=UsbMixerPolicy.eligibleRoute(selected,route(),ids)
                val device=ownedDevice
                if(device!=null){
                    if(!valid||device.id!=selected){
                        if(!clearOwned())return
                    }else if(manager.getPreferredMixerAttributes(attrs,device)==ownedProfile){
                        UsbMixerStatus.publish("Mixer preference accepted by Android; actual output unverified.",ownedLabel)
                        return
                    }else{
                        ownedDevice=null;ownedProfile=null;ownedLabel=null
                        UsbMixerStatus.publish("Mixer preference no longer reported; waiting for next configuration.")
                        return
                    }
                }
                UsbMixerStatus.publish(when{
                    selected==null->"System mixer preference (no override)."
                    !valid->"Selected DAC is not the sole anticipated media route; no override."
                    else->"Waiting for next Hi-Res audio configuration."
                })
            }catch(_:Exception){
                if(clearOwned())UsbMixerStatus.publish("USB mixer query unavailable; no override.")
            }
        }

        fun configure(selected:Int?,expected:PcmDescriptor?){
            if(!clearOwned())return
            if(selected==null){UsbMixerStatus.publish("System mixer preference (no override).");return}
            try{
                val devices=devices()
                if(!UsbMixerPolicy.eligibleRoute(selected,route(),devices.map{it.id})){
                    UsbMixerStatus.publish("Selected DAC is not the sole anticipated route; no override.");return
                }
                val device=devices.first{it.id==selected}
                if(expected==null){UsbMixerStatus.publish("Unsupported or unknown PCM format; no override.");return}
                val profiles=manager.getSupportedMixerAttributes(device)
                val mapped=profiles.map{p->
                    val f=p.format
                    MixerProfile(PcmDescriptor(f.sampleRate,f.channelCount,pcmEncoding(f.encoding)),
                        p.mixerBehavior==android.media.AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT,f.channelMask)
                }
                val match=UsbMixerPolicy.matchingDefault(expected,mapped,AudioFormat.CHANNEL_OUT_STEREO)
                val index=mapped.indexOf(match)
                if(index<0){UsbMixerStatus.publish("No exact default USB mixer profile for ${expected.label()}; no override.");return}
                val chosen=profiles[index]
                if(chosen.mixerBehavior!=android.media.AudioMixerAttributes.MIXER_BEHAVIOR_DEFAULT){
                    UsbMixerStatus.publish("Non-default mixer profile skipped; no override.");return
                }
                if(manager.getPreferredMixerAttributes(attrs,device)!=null){
                    UsbMixerStatus.publish("Existing mixer preference left unchanged.");return
                }
                if(!manager.setPreferredMixerAttributes(attrs,device,chosen)){
                    UsbMixerStatus.publish("Android rejected mixer preference; no override.");return
                }
                ownedDevice=device;ownedProfile=chosen;ownedLabel=expected.label()
                if(manager.getPreferredMixerAttributes(attrs,device)==chosen){
                    UsbMixerStatus.publish("Mixer preference accepted by Android; actual output unverified.",ownedLabel)
                }else{
                    if(clearOwned())UsbMixerStatus.publish("Mixer preference not confirmed; no override.")
                }
            }catch(_:Exception){
                if(clearOwned())UsbMixerStatus.publish("USB mixer request failed; no override.")
            }
        }
    }
}
