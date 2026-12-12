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
import android.os.Bundle
import java.util.UUID
import kotlinx.coroutines.sync.Mutex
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
    private external fun nativeCheckRegistration(script:ByteArray,invoke:Boolean):Boolean
    fun registration(script:ByteArray,invoke:Boolean):Boolean=NativeCore.available&&
        runCatching{nativeCheckRegistration(script,invoke)}.getOrDefault(false)
    fun run():Boolean=NativeCore.available&&runCatching{nativeSelfTest()}.getOrDefault(false)
}

/** Non-exported isolated service. Explicit one-shot registration checks
 * accept bounded script bytes only; no metadata, credentials, or host callbacks. */
class ExtensionIsolationService:Service(){
    private lateinit var thread:HandlerThread
    private lateinit var receiver:Messenger
    override fun onCreate(){
        super.onCreate()
        thread=HandlerThread("extension-probe").apply{start()}
        receiver=Messenger(Handler(thread.looper){message->
            if(message.what==ExtensionIsolationPolicy.PROBE||message.what==ExtensionWorkerProtocol.REGISTER||
                message.what==ExtensionWorkerProtocol.INVOKE_TEST){
                val reply=message.replyTo
                val fields=message.peekData()
                val version=fields?.getInt(ExtensionWorkerProtocol.PROTOCOL,-1)?:-1
                val nonce=fields?.getString(ExtensionWorkerProtocol.NONCE)
                // The explicit non-exported service is reachable by the app.
                // Reject old/malformed messages before invoking native code.
                if(reply!=null&&message.sendingUid>0&&message.sendingUid!=Process.myUid()&&
                    ExtensionWorkerProtocol.valid(version,nonce)){
                    val denied=checkSelfPermission(Manifest.permission.INTERNET)==PackageManager.PERMISSION_DENIED
                    var flags=if(denied)ExtensionIsolationPolicy.INTERNET_DENIED else 0
                    // Fail closed if the isolated worker unexpectedly has internet permission.
                    val registration=message.what!=ExtensionIsolationPolicy.PROBE
                    val invoke=message.what==ExtensionWorkerProtocol.INVOKE_TEST
                    val passed=if(!denied)false else if(!registration)NativeExtensionProbe.run() else runCatching{
                        val script=fields?.getByteArray(ExtensionWorkerProtocol.SCRIPT)
                        val hash=fields?.getString(ExtensionWorkerProtocol.SCRIPT_SHA)
                        script!=null&&script.size in 1..ExtensionExecutionRequest.MAX_IPC_SCRIPT&&
                            ExtensionPackage.digest(script)==hash&&NativeExtensionProbe.registration(script,invoke)
                    }.getOrDefault(false)
                    if(passed)flags=flags or ExtensionIsolationPolicy.VM_OK
                    val response=Message.obtain(null,when{
                        invoke->ExtensionWorkerProtocol.INVOKE_TEST_REPLY
                        registration->ExtensionWorkerProtocol.REGISTER_REPLY
                        else->ExtensionIsolationPolicy.REPLY
                    },Process.myUid(),flags)
                    response.data=Bundle().apply{
                        putInt(ExtensionWorkerProtocol.PROTOCOL,version)
                        putString(ExtensionWorkerProtocol.NONCE,nonce)
                    }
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
    private val mutex=Mutex()
    private val gate=ExtensionWorkerProtocol.Gate()
    suspend fun run(context:Context):Boolean=runGuarded(context,null,false,null)
    private class Consent(val store:ExtensionCapabilityStore,val entry:ExtensionArchiveStore.Entry,
        val lease:ExtensionConsentEpoch.Lease){
        fun current():Boolean=store.ifCurrent(entry,lease){true}==true
        fun send(action:()->Unit):Boolean=store.ifCurrent(entry,lease){action();true}==true
    }

    // No generic evaluation entry point; only exact, freshly approved archives.
    suspend fun checkRegistration(context:Context,archives:ExtensionArchiveStore,
        capabilities:ExtensionCapabilityStore,entry:ExtensionArchiveStore.Entry,invoke:Boolean=false):Boolean{
        val lease=withContext(Dispatchers.IO){capabilities.lease(entry)}?:return false
        val consent=Consent(capabilities,entry,lease)
        val request=withContext(Dispatchers.IO){capabilities.prepareRequest(entry)}
        val approved=withContext(Dispatchers.IO){request.stillApproved(archives,entry,capabilities::approved)&&consent.current()}
        if(!approved)return false
        val registered=runGuarded(context,request,invoke,consent)
        return registered&&withContext(Dispatchers.IO){
            request.stillApproved(archives,entry,capabilities::approved)&&consent.current()
        }
    }
    private suspend fun runGuarded(context:Context,registration:ExtensionExecutionRequest?,
        invoke:Boolean,consent:Consent?):Boolean=withContext(Dispatchers.Main.immediate){
        if(!mutex.tryLock())return@withContext false
        val session=registration?.session?:ExtensionWorkerProtocol.Session(UUID.randomUUID().toString().replace("-",""))
        if(!gate.begin(session)){
            mutex.unlock()
            return@withContext false
        }
        try{runSession(context,session,registration,invoke,consent)}finally{
            gate.cancel(session)
            mutex.unlock()
        }
    }

    private suspend fun runSession(context:Context,session:ExtensionWorkerProtocol.Session,
        registration:ExtensionExecutionRequest?,invoke:Boolean,consent:Consent?):Boolean{
        val app=context.applicationContext
        val result=CompletableDeferred<Boolean>()
        val receiver=Messenger(Handler(Looper.getMainLooper()){message->
            val expected=when{
                invoke->ExtensionWorkerProtocol.INVOKE_TEST_REPLY
                registration!=null->ExtensionWorkerProtocol.REGISTER_REPLY
                else->ExtensionIsolationPolicy.REPLY
            }
            if(message.what==expected){
                val fields=message.peekData()
                if(session.accepts(fields?.getInt(ExtensionWorkerProtocol.PROTOCOL,-1)?:-1,
                        fields?.getString(ExtensionWorkerProtocol.NONCE),message.sendingUid,message.arg1,
                        Process.myUid(),message.arg2)&&gate.finish(session)){
                    result.complete(consent?.current()!=false)
                }
            }
            true
        })
        val connection=object:ServiceConnection{
            override fun onServiceConnected(name:ComponentName,binder:IBinder){
                if(result.isCompleted)return
                try{
                    val request=Message.obtain(null,when{
                        invoke->ExtensionWorkerProtocol.INVOKE_TEST
                        registration!=null->ExtensionWorkerProtocol.REGISTER
                        else->ExtensionIsolationPolicy.PROBE
                    })
                    request.replyTo=receiver
                    request.data=Bundle().apply{
                        putInt(ExtensionWorkerProtocol.PROTOCOL,session.version)
                        putString(ExtensionWorkerProtocol.NONCE,session.nonce)
                        registration?.let{
                            putByteArray(ExtensionWorkerProtocol.SCRIPT,it.scriptSnapshot())
                            putString(ExtensionWorkerProtocol.SCRIPT_SHA,it.scriptSha256)
                        }
                    }
                    if(consent==null)Messenger(binder).send(request)
                    else if(!consent.send{Messenger(binder).send(request)})result.complete(false)
                }catch(_:Exception){result.complete(false)}
            }
            override fun onServiceDisconnected(name:ComponentName){result.complete(false)}
            override fun onBindingDied(name:ComponentName){result.complete(false)}
            override fun onNullBinding(name:ComponentName){result.complete(false)}
        }
        val bound=try{
            app.bindService(Intent(app,ExtensionIsolationService::class.java),connection,Context.BIND_AUTO_CREATE)
        }catch(_:Exception){false}
        if(!bound)return false
        return try{withTimeoutOrNull(ExtensionWorkerProtocol.TIMEOUT_MS){result.await()}?:false}
        finally{
            result.cancel()
            runCatching{app.unbindService(connection)}
        }
    }
}
