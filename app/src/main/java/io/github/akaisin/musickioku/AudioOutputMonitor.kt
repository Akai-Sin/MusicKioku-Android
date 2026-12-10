package io.github.akaisin.musickioku

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

object AudioOutputStatus {
    private val outputMutable=MutableStateFlow(OutputSnapshot())
    val output=outputMutable.asStateFlow()
    private val inputMutable=MutableStateFlow<PcmDescriptor?>(null)
    val input=inputMutable.asStateFlow()
    internal fun publish(snapshot:OutputSnapshot){outputMutable.value=snapshot}
    internal fun sinkInput(format:PcmDescriptor?){inputMutable.value=format}
}

internal fun pcmEncoding(value:Int):String = when(value){
    AudioFormat.ENCODING_PCM_8BIT -> "PCM 8-bit"
    AudioFormat.ENCODING_PCM_16BIT -> "PCM 16-bit"
    AudioFormat.ENCODING_PCM_FLOAT -> "PCM float32"
    21 -> "PCM 24-bit packed"
    22 -> "PCM 32-bit"
    AudioFormat.ENCODING_AC3 -> "AC-3"
    AudioFormat.ENCODING_E_AC3 -> "E-AC-3"
    AudioFormat.ENCODING_DTS -> "DTS"
    else -> if(value>0)"Encoding $value" else "Unknown"
}
private fun isUsb(type:Int)=type==AudioDeviceInfo.TYPE_USB_DEVICE ||
    type==AudioDeviceInfo.TYPE_USB_HEADSET || type==AudioDeviceInfo.TYPE_USB_ACCESSORY
private fun deviceKind(type:Int):String=when(type){
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Speaker"
    AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired headphones"
    AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headset"
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP"
    AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth SCO"
    AudioDeviceInfo.TYPE_USB_DEVICE,AudioDeviceInfo.TYPE_USB_HEADSET,AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB audio"
    AudioDeviceInfo.TYPE_HDMI,AudioDeviceInfo.TYPE_HDMI_ARC,AudioDeviceInfo.TYPE_HDMI_EARC -> "HDMI"
    AudioDeviceInfo.TYPE_BLE_HEADSET,AudioDeviceInfo.TYPE_BLE_SPEAKER -> "Bluetooth LE"
    else -> "Output type $type"
}

/** Service-owned, read-only monitor. Anticipated route is not an AudioTrack route measurement. */
class AudioOutputMonitor(context:Context){
    private val manager=context.applicationContext.getSystemService(AudioManager::class.java)
    private val attrs=AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
    private val handler=Handler(Looper.getMainLooper())
    private var closed=false
    private val callback=object:AudioDeviceCallback(){
        override fun onAudioDevicesAdded(addedDevices:Array<out AudioDeviceInfo>){refresh()}
        override fun onAudioDevicesRemoved(removedDevices:Array<out AudioDeviceInfo>){refresh()}
    }
    init{
        runCatching{manager?.registerAudioDeviceCallback(callback,handler)}
        refresh()
    }
    @RequiresApi(34)
    private fun profiles(device:AudioDeviceInfo):List<MixerProfile> =
        manager?.getSupportedMixerAttributes(device).orEmpty().take(128).map{
            val f=it.format
            MixerProfile(PcmDescriptor(f.sampleRate,f.channelCount,pcmEncoding(f.encoding)),
                it.mixerBehavior==AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT,f.channelMask)
        }.distinct()
    @RequiresApi(33)
    private fun anticipated():List<Int> = manager?.getAudioDevicesForAttributes(attrs).orEmpty().map{it.id}.distinct()
    fun refresh(){
        if(closed)return
        val sdk=Build.VERSION.SDK_INT
        val audioManager=manager ?: run {
            AudioOutputStatus.publish(OutputSnapshot(sdk=sdk,routeStatus="Android audio service unavailable."))
            return
        }
        val devices=runCatching{audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).take(64).map{d->
            val usb=isUsb(d.type)
            val queried=if(sdk>=34 && usb)runCatching{profiles(d)}else null
            val profiles=queried?.getOrNull().orEmpty()
            val status=when{
                !usb->"USB mixer capability query not applicable."
                sdk<34->"Mixer profiles require Android 14+."
                queried?.isFailure==true->"Mixer profile query unavailable."
                profiles.isEmpty()->"No mixer profiles reported."
                profiles.any{it.bitPerfect}->"Bit-perfect capability advertised (not active)."
                else->"No bit-perfect profile advertised."
            }
            OutputDevice(d.id,d.productName.toString().ifBlank{deviceKind(d.type)},deviceKind(d.type),usb,
                AudioOutputMath.values(d.sampleRates),AudioOutputMath.values(d.channelCounts),
                d.encodings.map(::pcmEncoding).distinct().take(32),profiles,status)
        }}.getOrDefault(emptyList())
        val route=if(sdk>=33)runCatching{anticipated()}.getOrDefault(emptyList())else emptyList()
        val routeStatus=if(sdk<33)"Anticipated route query requires Android 13+." else
            if(route.isEmpty())"Anticipated route not reported." else "Anticipated route not in connected device list."
        val rate=runCatching{audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()?:0}.getOrDefault(0)
        val frames=runCatching{audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull()?:0}.getOrDefault(0)
        AudioOutputStatus.publish(OutputSnapshot(sdk,devices,route,routeStatus,rate,frames))
    }
    fun close(){
        closed=true
        runCatching{manager?.unregisterAudioDeviceCallback(callback)}
        AudioOutputStatus.publish(OutputSnapshot())
        AudioOutputStatus.sinkInput(null)
    }
}

/** Capture the configured input to Media3's sink, BEFORE conversion/processing,
 * not the physical AudioTrack or DAC sample format. */
@UnstableApi
class ReportingAudioSink(sink:AudioSink,private val usbMixer:UsbMixerPreference?=null):ForwardingAudioSink(sink){
    override fun configure(inputFormat:Format,specifiedBufferSize:Int,outputChannels:IntArray?){
        try{super.configure(inputFormat,specifiedBufferSize,outputChannels)}catch(e:Exception){usbMixer?.clear();throw e}
        usbMixer?.configure(inputFormat,outputChannels)
        val f=inputFormat
        AudioOutputStatus.sinkInput(PcmDescriptor(f.sampleRate,f.channelCount,
            if(f.sampleMimeType=="audio/raw")pcmEncoding(f.pcmEncoding)else f.sampleMimeType?: "Unknown"))
    }
    override fun reset(){try{super.reset()}finally{usbMixer?.clear();AudioOutputStatus.sinkInput(null)}}
}
