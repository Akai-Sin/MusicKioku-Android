package io.github.akaisin.musickioku

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
fun AudioOutputSummary(){
    val snapshot by AudioOutputStatus.output.collectAsState()
    val input by AudioOutputStatus.input.collectAsState()
    val usb by UsbMixerStatus.state.collectAsState()
    val track by AudioTrackStatus.state.collectAsState()
    Column(verticalArrangement=Arrangement.spacedBy(3.dp)){
        Text("Audio output",fontWeight=FontWeight.Bold)
        Text("Anticipated media route: ${AudioOutputMath.routeLabel(snapshot)}")
        Text("Last sink input: ${input?.label()?:"Unknown"}")
        Text("AudioTrack configuration: ${track.track?.format?.label()?:"Not initialized"}")
        track.track?.let{t->
            Text("AudioTrack buffer: ${t.bufferBytes} bytes · ${AudioTrackMath.bufferMs(t)?.let{"$it ms capacity"}?:"duration unknown"}",style=MaterialTheme.typography.bodySmall)
            Text("Offload: ${t.offload} · Tunneling: ${t.tunneling}",style=MaterialTheme.typography.bodySmall)
        }
        Text("Primary player underruns: ${track.underruns}",style=MaterialTheme.typography.bodySmall)
        track.lastFeedGapMs?.let{Text("Last underrun feed gap: $it ms",style=MaterialTheme.typography.bodySmall)}
        Text("System default: ${snapshot.systemRate.takeIf{it>0}?.let{"$it Hz"}?:"Unknown"}",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Text("USB mixer preference: ${usb.message}",style=MaterialTheme.typography.bodySmall)
        usb.accepted?.let{Text("Requested format: $it",style=MaterialTheme.typography.bodySmall)}
        Text("Android mixer; actual DAC format and bit-perfect playback are not verified.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun AudioOutputControls(){
    val snapshot by AudioOutputStatus.output.collectAsState()
    val input by AudioOutputStatus.input.collectAsState()
    var show by remember{mutableStateOf(false)}
    val context=LocalContext.current
    val settings=remember(context){OutputModeSettings(context)}
    val mode by OutputModeStatus.state.collectAsState()
    val selected by UsbMixerStatus.request.collectAsState()
    val track by AudioTrackStatus.state.collectAsState()
    val preload by PreloadStatus.state.collectAsState()
    val preloadSettings=remember(context){PreloadSettings(context)}
    var preloadEnabled by remember(preloadSettings){mutableStateOf(preloadSettings.enabled())}
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        AudioOutputSummary()
        Text("Playback mode",fontWeight=FontWeight.Bold)
        Row(verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text("Prefer Hi-Res PCM")
                Text("Float output where supported; app DSP/EQ/AutoMix off.",style=MaterialTheme.typography.bodySmall)
            }
            Switch(checked=mode.requested==OutputMode.HI_RES,enabled=mode.active!=null,
                onCheckedChange={settings.save(if(it)OutputMode.HI_RES else OutputMode.DSP)})
        }
        Text("Active: ${mode.active?.name?:"Unavailable"} · ${mode.message}",style=MaterialTheme.typography.bodySmall)
        Text("Pause to apply; queue and position retained, playback stays paused. Hi-Res does not mean verified bit-perfect.",style=MaterialTheme.typography.bodySmall)
        Text("Media buffer",fontWeight=FontWeight.Bold)
        BufferProfile.entries.forEach{profile->
            Row(verticalAlignment=Alignment.CenterVertically){
                RadioButton(selected=mode.requestedBuffer==profile,enabled=mode.active!=null,onClick={settings.saveBuffer(profile)})
                Column(Modifier.weight(1f)){
                    Text(profile.label)
                    Text("${profile.minMs/1000}–${profile.maxMs/1000} s · ${profile.targetMiB} MiB target",style=MaterialTheme.typography.bodySmall)
                }
            }
        }
        Text("Active buffer: ${mode.activeBuffer?.label?:"Unavailable"} · Pause to apply. Targets are not a hard RAM cap.",style=MaterialTheme.typography.bodySmall)
        mode.activeBuffer?.let{active->
            if(AudioTrackMath.recommended(active,track.underruns)!=null)Text("Repeated AudioTrack underruns. Try Deep buffer; underruns can also be caused by device or CPU issues.",style=MaterialTheme.typography.bodySmall)
        }
        Text("Next-track preload",fontWeight=FontWeight.Bold)
        Row(verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text("Preload local files into RAM")
                Text("Optional; only supported local files with known size.",style=MaterialTheme.typography.bodySmall)
            }
            Switch(checked=preloadEnabled,onCheckedChange={preloadEnabled=it;preloadSettings.save(it)})
        }
        Text(preload.message + if(preload.bytes>0)" · ${preload.bytes/1024} KiB" else "",style=MaterialTheme.typography.bodySmall)
        Text("Per-file limit: ${preload.limit/PreloadPolicy.MIB} MiB; shared snapshot budget 32 MiB. No disk cache.",style=MaterialTheme.typography.bodySmall)
        OutlinedButton(onClick={show=true}){Text("Output devices & USB DAC")}
    }
    if(show)AlertDialog(onDismissRequest={show=false},title={Text("Audio output capabilities")},text={
        Column(Modifier.heightIn(max=480.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
            Text("Android API ${snapshot.sdk} · Connected outputs: ${snapshot.devices.size}")
            Text("USB sample-rate matching (experimental)",fontWeight=FontWeight.Bold)
            Text("Select a USB DAC already routed by Android. Hi-Res only; applies on the next sink configuration, not necessarily immediately. Only exact default mixer profiles; never forces bit-perfect.")
            TextButton(onClick={UsbMixerStatus.select(null)},enabled=selected!=null){Text("Use system mixer")}
            Text("System default buffer: ${snapshot.systemBufferFrames.takeIf{it>0}?.let{"$it frames"}?:"Unknown"} (not measured latency)")
            if(snapshot.devices.isEmpty())Text("No output devices reported.")
            snapshot.devices.forEach{d->
                HorizontalDivider()
                Text(d.name,fontWeight=FontWeight.Bold)
                Text(d.kind + if(d.id in snapshot.anticipatedIds)" · anticipated route" else "")
                Text("Supported rates: ${d.rates.joinToString().ifBlank{"Unspecified"}} Hz")
                Text("Channel counts: ${d.channels.joinToString().ifBlank{"Unspecified"}}")
                Text("Encodings: ${d.encodings.joinToString().ifBlank{"Unspecified"}}")
                if(d.usb){
                    Text(d.profileStatus)
                    if(snapshot.sdk>=34){
                        OutlinedButton(onClick={UsbMixerStatus.select(d.id)},
                            enabled=mode.active==OutputMode.HI_RES && selected!=d.id && d.id in snapshot.anticipatedIds){
                            Text(if(selected==d.id)"Selected for matching" else "Match USB mixer")
                        }
                    }
                    val matching=AudioOutputMath.exactProfiles(input,d)
                    if(matching.isNotEmpty())Text("A reported bit-perfect profile matches the sink input rate/channels/encoding. Not proof of active bit-perfect output or matching channel layout.")
                    d.profiles.take(32).forEach{profile->
                        Text("${profile.pcm.label()} · ${if(profile.bitPerfect)"Bit-perfect capable" else "Default mixer"}",
                            style=MaterialTheme.typography.bodySmall)
                    }
                    if(d.profiles.size>32)Text("Additional profiles omitted.")
                }
            }
            Text("Capabilities are advertised by Android, not negotiated playback settings. Bluetooth codec, hardware sample rate, actual latency and bit-perfect status are unverified.",
                style=MaterialTheme.typography.bodySmall)
        }
    },confirmButton={TextButton(onClick={show=false}){Text("Close")}})
}
