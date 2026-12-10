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
        Text("Duration: ${config.seconds} s")
        Slider(value=config.seconds.toFloat(),onValueChange={config=config.copy(seconds=it.roundToInt().coerceIn(1,12))},
            onValueChangeFinished={store.save(config)},enabled=config.enabled,valueRange=1f..12f,steps=10)
        Text("Local consecutive tracks only; bypassed with EQ/DSP, speed/pitch, repeat or shuffle. Handoff is experimental and may not be gapless.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
