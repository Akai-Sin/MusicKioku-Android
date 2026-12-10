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
fun EqualizerSettings() {
    val context=LocalContext.current
    val settings=remember(context){EqSettings(context)}
    var config by remember(settings){mutableStateOf(settings.load())}
    var menu by remember{mutableStateOf(false)}
    val status by EqualizerStatus.state.collectAsState()
    fun update(value: EqConfig) { config=value; settings.save(value) }
    Column(verticalArrangement=Arrangement.spacedBy(4.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("Equalizer",fontWeight=FontWeight.Bold,modifier=Modifier.weight(1f))
            Switch(checked=config.enabled,onCheckedChange={update(config.copy(enabled=it))})
        }
        Text(status.text,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("Prevent clipping",modifier=Modifier.weight(1f))
            Switch(checked=config.noClip,onCheckedChange={update(config.copy(noClip=it))})
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Box{
                OutlinedButton(onClick={menu=true}){Text(EqualizerCurves.presetName(config.gains))}
                DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                    EqualizerCurves.presets.forEach { (name,gains) ->
                        DropdownMenuItem(text={Text(name)},onClick={update(config.copy(gains=gains));menu=false})
                    }
                }
            }
            TextButton(onClick={update(config.copy(gains=List(10){0f}))}){Text("Reset")}
        }
        EqualizerCurves.frequencies.forEachIndexed { i,hz ->
            Row(verticalAlignment=Alignment.CenterVertically){
                Text(if(hz>=1000) "${(hz/1000).toInt()} kHz" else "${hz.roundToInt()} Hz",modifier=Modifier.width(64.dp))
                Slider(value=config.gains[i],onValueChange={value ->
                    // Preview during drag; apply once on release to avoid repeated device calls.
                    config=config.copy(gains=config.gains.toMutableList().apply{set(i,(value*2).roundToInt()/2f)})
                },onValueChangeFinished={settings.save(config)},enabled=config.enabled,valueRange=-12f..12f,modifier=Modifier.weight(1f))
                Text("${config.gains[i]} dB",modifier=Modifier.width(72.dp))
            }
        }
        Text("Original desktop Rust 10-band EQ and no-clip algorithm through the Android PCM adapter.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
