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
fun DspControls(){
    val context=LocalContext.current
    val store=remember(context){DspSettings(context)}
    var v by remember(store){mutableStateOf(store.load())}
    val status by DspStatus.state.collectAsState()
    fun save(next:DesktopDspSettings){v=next;store.save(next)}
    Column(verticalArrangement=Arrangement.spacedBy(5.dp)){
        Text("Audio DSP",fontWeight=FontWeight.Bold)
        Text(status,style=MaterialTheme.typography.bodySmall)
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("Limiter",modifier=Modifier.weight(1f))
            Switch(checked=v.limiter,onCheckedChange={save(v.copy(limiter=it))})
        }
        Text("Crossfeed")
        listOf("Off","Light","Medium","Strong").forEachIndexed{i,name->
            Row(verticalAlignment=Alignment.CenterVertically){
                RadioButton(selected=v.crossfeed==i,onClick={save(v.copy(crossfeed=i))});Text(name)
            }
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("Mono",modifier=Modifier.weight(1f))
            Switch(checked=v.mono,onCheckedChange={save(v.copy(mono=it))})
        }
        Text("Balance: ${v.balance}")
        Slider(value=v.balance.toFloat(),onValueChange={v=v.copy(balance=it.roundToInt())},
            onValueChangeFinished={store.save(v)},valueRange=-100f..100f)
        Text("Reverb: ${v.reverb}%")
        Slider(value=v.reverb.toFloat(),onValueChange={v=v.copy(reverb=it.roundToInt())},
            onValueChangeFinished={store.save(v)},valueRange=0f..100f)
        listOf("Room","Hall","Big hall").forEachIndexed{i,name->
            Row(verticalAlignment=Alignment.CenterVertically){
                RadioButton(selected=v.room==i,onClick={save(v.copy(room=i))});Text(name)
            }
        }
        TextButton(onClick={save(DesktopDspSettings())}){Text("Reset DSP")}
        Text("Original desktop Rust effects; current Android PCM16 stereo adapter. Hi-Res bypasses effects.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
