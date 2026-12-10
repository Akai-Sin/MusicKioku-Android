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
fun DspControls() {
    val context=LocalContext.current
    val store=remember(context){DspSettings(context)}
    var value by remember(store){mutableStateOf(store.load())}
    val status by DspStatus.state.collectAsState()
    fun save(next:DspConfig){value=next;store.save(next)}
    Column(verticalArrangement=Arrangement.spacedBy(5.dp)){
        Text("Audio DSP",fontWeight=FontWeight.Bold)
        Text(status,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("Lookahead limiter (-1 dBFS)",modifier=Modifier.weight(1f))
            Switch(checked=value.limiter,onCheckedChange={save(value.copy(limiter=it,preampDb=if(it)value.preampDb else value.preampDb.coerceAtMost(0f)))})
        }
        Text("Preamp: ${value.preampDb} dB")
        Slider(value=value.preampDb,onValueChange={value=value.copy(preampDb=(it*2).roundToInt()/2f)},
            onValueChangeFinished={store.save(value)},valueRange=-12f..(if(value.limiter)6f else 0f))
        val label=when{value.balance<0f->"L ${(-value.balance*100).roundToInt()}%";value.balance>0f->"R ${(value.balance*100).roundToInt()}%";else->"Center"}
        Text("Stereo balance: $label")
        Slider(value=value.balance,onValueChange={value=value.copy(balance=(it*100).roundToInt()/100f)},
            onValueChangeFinished={store.save(value)},valueRange=-1f..1f)
        TextButton(onClick={save(DspConfig())}){Text("Reset DSP")}
        Text("Experimental PCM16 processing before Android output effects. The 2 ms lookahead limiter reduces sample peaks; it is not a true-peak limiter or bit-perfect mode.",
            style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
