package io.github.akaisin.musickioku

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Only the current foreground visualizer requests native analysis. */
object SpectrumStatus{
    data class Request(val active:Boolean=false,val generation:Long=0)
    @Volatile private var requested=Request()
    private val mutable=MutableStateFlow(List(24){0f})
    val bars=mutable.asStateFlow()
    fun request()=requested
    @Synchronized fun setActive(active:Boolean){
        if(requested.active==active)return
        requested=Request(active,requested.generation+1)
        mutable.value=List(24){0f}
    }
    @Synchronized fun clear(){mutable.value=List(24){0f}}
    @Synchronized fun publish(request:Request,values:FloatArray){
        if(request==requested&&request.active&&values.size==24)
            mutable.value=values.map{if(it.isFinite())it.coerceIn(0f,1f)else 0f}
    }
}

@Composable
fun DesktopSpectrum(playing:Boolean,effectsAvailable:Boolean){
    val owner=LocalContext.current as? LifecycleOwner
    var foreground by remember(owner){mutableStateOf(owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED)==true)}
    DisposableEffect(owner){
        val observer=LifecycleEventObserver{_,_->foreground=owner?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED)==true}
        owner?.lifecycle?.addObserver(observer)
        onDispose{owner?.lifecycle?.removeObserver(observer)}
    }
    var visible by remember{mutableStateOf(false)}
    val active=visible&&playing&&effectsAvailable&&foreground
    DisposableEffect(active){
        SpectrumStatus.setActive(active)
        onDispose{SpectrumStatus.setActive(false)}
    }
    val bars by SpectrumStatus.bars.collectAsState()
    TextButton(onClick={visible=!visible},enabled=effectsAvailable){Text(if(visible)"Hide visualizer" else "Show visualizer")}
    if(visible){
        val color=MaterialTheme.colorScheme.primary
        Canvas(Modifier.fillMaxWidth().height(56.dp)){
            val step=size.width/24f
            bars.forEachIndexed{i,v->
                val h=if(active)size.height*v else 0f
                if(h>0f)drawRect(color,topLeft=Offset(i*step+step*0.12f,size.height-h),size=Size(step*0.76f,h))
            }
        }
    }
}
