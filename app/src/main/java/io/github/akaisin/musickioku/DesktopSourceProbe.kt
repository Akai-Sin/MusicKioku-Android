package io.github.akaisin.musickioku

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Preflight for the future service router. No output, cache writes or session mutation.
 * A positive probe is not a guarantee that the rest of a file is decodable. */
internal object DesktopSourceProbe {
    private val io=Dispatchers.IO.limitedParallelism(1)
    private external fun nativeInspect(fd:Int,start:Long,len:Long,at:Long,result:LongArray):Boolean
    suspend fun inspect(context:Context,uri:Uri,positionMs:Long):SourceCompatibility.Format?=withContext(io){
        currentCoroutineContext().ensureActive()
        if(!NativeCore.available||positionMs<0||!SourceCompatibility.localCandidate(uri.scheme,uri.authority))return@withContext null
        try{
            val format=context.contentResolver.openAssetFileDescriptor(uri,"r")?.use{
                if(it.length<=0L||it.startOffset<0L)return@use null
                val result=LongArray(3)
                if(nativeInspect(it.parcelFileDescriptor.fd,it.startOffset,it.length,positionMs,result))
                    SourceCompatibility.format(result) else null
            }
            currentCoroutineContext().ensureActive()
            format
        }catch(e:CancellationException){throw e}
        catch(_:Exception){null}
        catch(_:LinkageError){null}
    }
}
