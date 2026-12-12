package io.github.akaisin.musickioku

import android.Manifest
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal object NativeExtensionProbe {
    private external fun nativeSelfTest():Boolean
    fun run():Boolean=NativeCore.available&&runCatching{nativeSelfTest()}.getOrDefault(false)
}

/** Non-exported isolated service. No extras, script input, file descriptors,
 * storage, credentials, or host callbacks are exposed to this worker. */
class ExtensionIsolationService:Service(){
    private lateinit var thread:HandlerThread
    private lateinit var receiver:Messenger
    override fun onCreate(){
        super.onCreate()
        thread=HandlerThread("extension-probe").apply{start()}
        receiver=Messenger(Handler(thread.looper){message->
            if(message.what==ExtensionIsolationPolicy.PROBE){
                val reply=message.replyTo
                if(reply!=null){
                    val denied=checkSelfPermission(Manifest.permission.INTERNET)==PackageManager.PERMISSION_DENIED
                    var flags=if(denied)ExtensionIsolationPolicy.INTERNET_DENIED else 0
                    // Fail closed if the isolated worker unexpectedly has internet permission.
                    if(denied&&NativeExtensionProbe.run())flags=flags or ExtensionIsolationPolicy.VM_OK
                    val response=Message.obtain(null,ExtensionIsolationPolicy.REPLY,Process.myUid(),flags)
                    runCatching{reply.send(response)}
                }
            }
            true
        })
    }
    override fun onBind(intent:Intent?):IBinder=receiver.binder
    override fun onDestroy(){
        thread.quitSafely()
        super.onDestroy()
    }
}

/** Bind explicitly, accept only the fixed result, and release the binding
 * on timeout, cancellation, disconnect or completion. */
internal object ExtensionIsolationProbe {
    suspend fun run(context:Context):Boolean=withContext(Dispatchers.Main.immediate){
        val app=context.applicationContext
        val result=CompletableDeferred<Boolean>()
        val receiver=Messenger(Handler(Looper.getMainLooper()){message->
            if(message.what==ExtensionIsolationPolicy.REPLY){
                result.complete(ExtensionIsolationPolicy.verified(Process.myUid(),message.arg1,message.arg2))
            }
            true
        })
        val connection=object:ServiceConnection{
            override fun onServiceConnected(name:ComponentName,binder:IBinder){
                if(result.isCompleted)return
                try{
                    val request=Message.obtain(null,ExtensionIsolationPolicy.PROBE)
                    request.replyTo=receiver
                    Messenger(binder).send(request)
                }catch(_:Exception){result.complete(false)}
            }
            override fun onServiceDisconnected(name:ComponentName){result.complete(false)}
            override fun onBindingDied(name:ComponentName){result.complete(false)}
            override fun onNullBinding(name:ComponentName){result.complete(false)}
        }
        val bound=try{
            app.bindService(Intent(app,ExtensionIsolationService::class.java),connection,Context.BIND_AUTO_CREATE)
        }catch(_:Exception){false}
        if(!bound)return@withContext false
        try{withTimeoutOrNull(5000){result.await()}?:false}
        finally{
            result.cancel()
            runCatching{app.unbindService(connection)}
        }
    }
}
