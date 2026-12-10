package io.github.akaisin.musickioku

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

@Composable
fun CrossfadeControls(){
    val context=LocalContext.current
    val store=remember(context){CrossfadeSettings(context)}
    var config by remember(store){mutableStateOf(store.load())}
    val status by CrossfadeStatus.state.collectAsState()
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("Crossfade (experimental)",fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f))
            Switch(checked=config.enabled,onCheckedChange={config=config.copy(enabled=it);store.save(config)})
        }
        Text(status,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text("AutoMix (experimental)",fontWeight=FontWeight.SemiBold)
                Text("Original desktop tail scan, BPM and transition duration for supported local files.",style=MaterialTheme.typography.bodySmall)
            }
            Switch(checked=config.automix,enabled=config.enabled,onCheckedChange={config=config.copy(automix=it);store.save(config)})
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text("Bass swap (140 Hz)",fontWeight=FontWeight.SemiBold)
                Text("Experimental low-band handoff; PCM16 stereo only.",style=MaterialTheme.typography.bodySmall)
            }
            Switch(checked=config.bassSwap,enabled=config.enabled&&config.automix,onCheckedChange={config=config.copy(bassSwap=it);store.save(config)})
        }
        Text(if(config.automix)"Base duration: ${config.seconds} s" else "Duration: ${config.seconds} s")
        Slider(value=config.seconds.toFloat(),onValueChange={config=config.copy(seconds=it.roundToInt().coerceIn(1,12))},
            onValueChangeFinished={store.save(config)},enabled=config.enabled,valueRange=1f..12f,steps=10)
        Text("Local consecutive tracks only; bypassed with EQ/DSP, speed/pitch, repeat or shuffle. Handoff is experimental and may not be gapless. Bass swap is approximate because the two audio sinks buffer independently. Original intro skip (up to 8 seconds, -46 dBFS for AutoMix / -60 dBFS for Crossfade) applies only to supported local files. Tail silence is measured but not yet trimmed by the interim mixer.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
