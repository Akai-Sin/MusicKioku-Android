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
                Text("Adaptive duration from recent PCM energy and estimated BPM.",style=MaterialTheme.typography.bodySmall)
            }
            Switch(checked=config.automix,enabled=config.enabled,onCheckedChange={config=config.copy(automix=it);store.save(config)})
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text("Skip quiet intro",fontWeight=FontWeight.SemiBold)
                Text("Optional, conservative -46 dBFS onset detection. Up to 2.5 s.",style=MaterialTheme.typography.bodySmall)
            }
            Switch(checked=config.introSkip,enabled=config.enabled&&config.automix,onCheckedChange={config=config.copy(introSkip=it);store.save(config)})
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text("Bass swap (140 Hz)",fontWeight=FontWeight.SemiBold)
                Text("Experimental low-band handoff; PCM16 stereo only.",style=MaterialTheme.typography.bodySmall)
            }
            Switch(checked=config.bassSwap,enabled=config.enabled&&config.automix,onCheckedChange={config=config.copy(bassSwap=it);store.save(config)})
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text("Beat alignment (experimental)",fontWeight=FontWeight.SemiBold)
                Text("Adjusts transition start up to 200 ms for compatible, confident beat grids.",style=MaterialTheme.typography.bodySmall)
            }
            Switch(checked=config.beatAlign,enabled=config.enabled&&config.automix,onCheckedChange={config=config.copy(beatAlign=it);store.save(config)})
        }
        Text(if(config.automix)"Base duration: ${config.seconds} s" else "Duration: ${config.seconds} s")
        Slider(value=config.seconds.toFloat(),onValueChange={config=config.copy(seconds=it.roundToInt().coerceIn(1,12))},
            onValueChangeFinished={store.save(config)},enabled=config.enabled,valueRange=1f..12f,steps=10)
        Text("Local consecutive tracks only; bypassed with EQ/DSP, speed/pitch, repeat or shuffle. Handoff is experimental and may not be gapless. Beat alignment is approximate, without tempo stretching. Bass swap is approximate because the two audio sinks buffer independently. Intro skipping requires a supported local decoder.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
