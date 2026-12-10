package io.github.akaisin.musickioku

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

data class DesktopTailCue(val silenceMs:Long,val fadeMs:Long,val transitionMs:Long,val bpm:Float?)
object DesktopCueProbe {
    const val MAX_LEAD_MS=8000L
    private external fun nativeProbe(fd:Int,start:Long,length:Long,duration:Long,base:Int,mode:Int,result:LongArray):Boolean
    private suspend fun read(context:Context,uri:Uri,duration:Long,base:Int,mode:Int):LongArray?{
        val coroutine=currentCoroutineContext()
        coroutine.ensureActive()
        if(!NativeCore.available||uri.scheme!="content"||uri.authority !in setOf(
                "media","com.android.providers.media.documents","com.android.externalstorage.documents"))return null
        val afd=context.contentResolver.openAssetFileDescriptor(uri,"r")?:return null
        afd.use{
            val length=it.length
            if(length<=0L||it.startOffset<0L)return null
            val out=LongArray(4)
            val ok=runCatching{nativeProbe(it.parcelFileDescriptor.fd,it.startOffset,length,duration,base,mode,out)}.getOrDefault(false)
            coroutine.ensureActive()
            return if(ok)out else null
        }
    }
    suspend fun intro(context:Context,uri:Uri,auto:Boolean):Long=
        read(context,uri,0L,6000,if(auto)1 else 0)?.get(0)?.coerceIn(0L,MAX_LEAD_MS)?:0L
    suspend fun tail(context:Context,uri:Uri,duration:Long,base:Int):DesktopTailCue?{
        val result=read(context,uri,duration,base,2)?:return null
        if(result[0] !in 0L..31000L||result[1] !in 0L..31000L||result[2] !in 3500L..9500L)return null
        return DesktopTailCue(result[0],result[1],result[2],(result[3]/100f).takeIf{it in 65f..180f})
    }
}
