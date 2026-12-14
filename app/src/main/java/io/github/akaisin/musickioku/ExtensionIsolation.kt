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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal object NativeExtensionProbe {
    private external fun nativeSelfTest():Boolean
    private external fun nativeCheckRegistration(script:ByteArray,invoke:Boolean,token:Long):Boolean
    private external fun nativeDiagnosticResult(script:ByteArray,token:Long):ByteArray?
    private external fun nativeStorageDiagnosticResult(script:ByteArray,snapshot:ByteArray,token:Long):ByteArray?
    private external fun nativeConfiguredDiagnosticResult(script:ByteArray,snapshot:ByteArray,configuration:ByteArray,writable:Boolean,event:ByteArray,token:Long):ByteArray?
    fun configuredDiagnostic(script:ByteArray,snapshot:ByteArray?,configuration:ByteArray,writable:Boolean,event:ByteArray?,token:Long):ByteArray?=if(NativeCore.available)
        runCatching{nativeConfiguredDiagnosticResult(script,snapshot?:ByteArray(0),configuration,writable,event?:ByteArray(0),token)}.getOrNull()?.takeIf{
            it.size in 5..(ExtensionWorkerProtocol.REPORT_BYTES+if(snapshot!=null||writable)ExtensionWorkerProtocol.MAX_STORAGE_FRAME else ExtensionSourceResult.MAX_RESULT_BYTES)
        }else null
    fun storageDiagnostic(script:ByteArray,snapshot:ByteArray,token:Long):ByteArray?=if(NativeCore.available)
        runCatching{nativeStorageDiagnosticResult(script,snapshot,token)}.getOrNull()?.takeIf{it.size in 9..(ExtensionWorkerProtocol.REPORT_BYTES+ExtensionWorkerProtocol.MAX_STORAGE_FRAME)}
        else null
    private external fun nativeBeginJob():Long
    private external fun nativeCancelJob(token:Long)
    private external fun nativeFinishJob(token:Long)
    fun begin():Long=if(NativeCore.available)runCatching{nativeBeginJob()}.getOrDefault(0L) else 0L
    fun cancel(token:Long){runCatching{nativeCancelJob(token)}}
    fun finish(token:Long){runCatching{nativeFinishJob(token)}}
    fun diagnosticResult(script:ByteArray,token:Long):ByteArray?=if(NativeCore.available)
        runCatching{nativeDiagnosticResult(script,token)}.getOrNull()?.takeIf{it.size in 5..(ExtensionWorkerProtocol.REPORT_BYTES+ExtensionSourceResult.MAX_RESULT_BYTES)}
        else null
    fun registration(script:ByteArray,token:Long):Boolean=NativeCore.available&&
        runCatching{nativeCheckRegistration(script,false,token)}.getOrDefault(false)
    fun run():Boolean=NativeCore.available&&runCatching{nativeSelfTest()}.getOrDefault(false)
}

/** Non-exported isolated service. Explicit one-shot registration checks
 * accept bounded script bytes only; no metadata, credentials, or host callbacks. */
class ExtensionIsolationService:Service(){
    private lateinit var thread:HandlerThread
    private lateinit var receiver:Messenger
    private val main=Handler(Looper.getMainLooper())
    private val owner=ExtensionWorkerOwner()
    override fun onCreate(){
        super.onCreate()
        thread=HandlerThread("extension-probe").apply{start()}
        // Receive cancellation on main even while native code occupies the worker.
        receiver=Messenger(Handler(Looper.getMainLooper()){message->
            runCatching{receive(message)}
            true
        })
    }
    private fun receive(message:Message){
        val fields=message.peekData()
        val version=fields?.getInt(ExtensionWorkerProtocol.PROTOCOL,-1)?:-1
        val nonce=fields?.getString(ExtensionWorkerProtocol.NONCE)?:return
        val uid=message.sendingUid
        if(uid<=0||uid==Process.myUid()||!ExtensionWorkerProtocol.valid(version,nonce))return
        if(message.what==ExtensionWorkerProtocol.CANCEL){
            owner.cancel(uid,nonce)?.let(NativeExtensionProbe::cancel)
            return
        }
        val registration=message.what==ExtensionWorkerProtocol.REGISTER
        val invoke=message.what==ExtensionWorkerProtocol.INVOKE_TEST
        if(!registration&&!invoke&&message.what!=ExtensionIsolationPolicy.PROBE)return
        val reply=message.replyTo?:return
        if(owner.busy())return
        val denied=checkSelfPermission(Manifest.permission.INTERNET)==PackageManager.PERMISSION_DENIED
        if(!denied)return
        val script=if(registration||invoke)fields?.getByteArray(ExtensionWorkerProtocol.SCRIPT) else null
        val hash=if(registration||invoke)fields?.getString(ExtensionWorkerProtocol.SCRIPT_SHA) else null
        if((registration||invoke)&&(script==null||script.size !in 1..ExtensionExecutionRequest.MAX_IPC_SCRIPT))return
        val snapshot=fields?.getByteArray(ExtensionWorkerProtocol.STORAGE)
        if(snapshot!=null&&(!invoke||snapshot.size !in 1..ExtensionPrivateStorage.MAX_BYTES))return
        val configuration=fields?.getByteArray(ExtensionWorkerProtocol.SETTINGS)
        if(configuration!=null&&(!invoke||configuration.size !in 1..ExtensionPrivateStorage.MAX_BYTES))return
        val writable=fields?.getBoolean(ExtensionWorkerProtocol.SETTINGS_WRITE,false)==true
        if(writable&&(!invoke||configuration==null||snapshot!=null))return
        val event=fields?.getByteArray(ExtensionWorkerProtocol.SETTING_EVENT)
        if(event!=null&&(!invoke||configuration==null||snapshot!=null||writable||event.size !in 1..8192))return
        val token=NativeExtensionProbe.begin()
        if(token<=0)return
        val job=ExtensionWorkerOwner.Job(uid,nonce,token)
        if(!owner.begin(job)){NativeExtensionProbe.finish(token);return}
        val posted=Handler(thread.looper).post{
            var diagnostic:ByteArray?=null
            val passed=try{
                if(!registration&&!invoke)NativeExtensionProbe.run()
                else if(script==null||ExtensionPackage.digest(script)!=hash)false
                else if(invoke){
                    diagnostic=when{
                        configuration!=null->NativeExtensionProbe.configuredDiagnostic(script,snapshot,configuration,writable,event,token)
                        snapshot!=null->NativeExtensionProbe.storageDiagnostic(script,snapshot,token)
                        else->NativeExtensionProbe.diagnosticResult(script,token)
                    }
                    diagnostic!=null
                }else NativeExtensionProbe.registration(script,token)
            }catch(_:Exception){false}
            finally{NativeExtensionProbe.finish(token)}
            main.post{
                if(owner.finish(job)){
                    val flags=ExtensionIsolationPolicy.INTERNET_DENIED or
                        (if(passed)ExtensionIsolationPolicy.VM_OK else 0)
                    val response=Message.obtain(null,when{
                        invoke->ExtensionWorkerProtocol.INVOKE_TEST_REPLY
                        registration->ExtensionWorkerProtocol.REGISTER_REPLY
                        else->ExtensionIsolationPolicy.REPLY
                    },Process.myUid(),flags)
                    response.data=Bundle().apply{
                        putInt(ExtensionWorkerProtocol.PROTOCOL,version)
                        putString(ExtensionWorkerProtocol.NONCE,nonce)
                        if(passed&&invoke)putByteArray(ExtensionWorkerProtocol.RESULT,diagnostic)
                    }
                    runCatching{reply.send(response)}
                }
            }
        }
        if(!posted){NativeExtensionProbe.finish(token);owner.finish(job)}
    }
    override fun onBind(intent:Intent?):IBinder=receiver.binder
    override fun onUnbind(intent:Intent?):Boolean{
        owner.cancelActive()?.let(NativeExtensionProbe::cancel)
        return super.onUnbind(intent)
    }
    override fun onDestroy(){
        owner.cancelActive()?.let(NativeExtensionProbe::cancel)
        thread.quitSafely()
        super.onDestroy()
    }
}

/** Bind explicitly, accept only the fixed result, and release the binding
 * on timeout, cancellation, disconnect or completion. */
internal object ExtensionIsolationProbe {
    private val mutex=Mutex()
    private val gate=ExtensionWorkerProtocol.Gate()
    suspend fun run(context:Context):Boolean=runGuarded(context,null,false,null,null,null,false,null)!=null
    private class Consent(val store:ExtensionCapabilityStore,val entry:ExtensionArchiveStore.Entry,
        val lease:ExtensionConsentEpoch.Lease){
        fun current():Boolean=store.ifCurrent(entry,lease){true}==true
        fun send(action:()->Unit):Boolean=store.ifCurrent(entry,lease){action();true}==true
    }

    // No generic evaluation entry point; only exact, freshly approved archives.
    suspend fun checkRegistration(context:Context,archives:ExtensionArchiveStore,
        capabilities:ExtensionCapabilityStore,entry:ExtensionArchiveStore.Entry,invoke:Boolean=false,
        includeSettings:Boolean=false,writeSettings:Boolean=false,eventKey:String?=null,
        onReport:(ExtensionDiagnosticReport)->Unit={}):Boolean{
        require((!includeSettings||invoke)&&(!writeSettings||includeSettings))
        require(eventKey==null||(invoke&&includeSettings&&!writeSettings))
        val lease=withContext(Dispatchers.IO){capabilities.lease(entry)}?:return false
        val consent=Consent(capabilities,entry,lease)
        val request=withContext(Dispatchers.IO){capabilities.prepareRequest(entry)}
        val approved=withContext(Dispatchers.IO){request.stillApproved(archives,entry,capabilities::approved)&&consent.current()}
        if(!approved)return false
        val privateStorage=ExtensionPrivateStorage(java.io.File(context.noBackupFilesDir,"extension-storage"))
        val snapshot=if(invoke&&!writeSettings&&eventKey==null&&capabilities.storageApproved(entry))withContext(Dispatchers.IO){
            capabilities.withStorage(entry,lease){privateStorage.snapshot(it)}
                ?:error("Storage approval changed.")
        }else null
        val settingsStore=ExtensionSettings(java.io.File(context.noBackupFilesDir,"extension-settings"),archives)
        val editor=if(includeSettings)withContext(Dispatchers.IO){
            capabilities.ifCurrent(entry,lease){settingsStore.open(entry)}
                ?:error("Settings approval changed.")
        }else null
        val configuration=editor?.let{settingsStore.diagnosticSnapshot(it)}
        val event=eventKey?.let{settingsStore.diagnosticEvent(checkNotNull(editor),it)}
        val wire=runGuarded(context,request,invoke,consent,snapshot?.json?.toByteArray(Charsets.UTF_8),
            configuration?.toByteArray(Charsets.UTF_8),writeSettings,event?.toByteArray(Charsets.UTF_8))?:return false
        val decoded=if(invoke)ExtensionDiagnosticReport.decode(wire,
            if(snapshot!=null||writeSettings)ExtensionWorkerProtocol.MAX_STORAGE_FRAME else ExtensionSourceResult.MAX_RESULT_BYTES)
            ?:return false else null
        val result=decoded?.payload?:wire
        val accepted=withContext(Dispatchers.IO){
            if(!request.stillApproved(archives,entry,capabilities::approved)||!consent.current())return@withContext false
            if(configuration!=null&&settingsStore.diagnosticSnapshot(entry)!=configuration)return@withContext false
            if(!consent.current())return@withContext false
            if(event!=null){
                return@withContext result.contentEquals("event-handled".toByteArray(Charsets.UTF_8))&&consent.current()
            }
            if(writeSettings){
                val frame=decodeStorageFrame(result)?:return@withContext false
                if(!ExtensionSourceResult.diagnosticAccepted(frame.first,request.extensionId,request.archiveSha256))return@withContext false
                val jobContext=kotlinx.coroutines.currentCoroutineContext()
                return@withContext capabilities.ifCurrent(entry,lease){
                    jobContext.ensureActive()
                    capabilities.changeSettings(entry){settingsStore.commitDiagnostic(checkNotNull(editor),frame.second)}
                }==true
            }
            if(snapshot==null)return@withContext !invoke||
                ExtensionSourceResult.diagnosticAccepted(result,request.extensionId,request.archiveSha256)
            val frame=decodeStorageFrame(result)?:return@withContext false
            if(!ExtensionSourceResult.diagnosticAccepted(frame.first,request.extensionId,request.archiveSha256))return@withContext false
            // Commit only while original lease is current, and compare the original storage snapshot.
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            capabilities.withStorage(entry,lease){privateStorage.commit(it,snapshot,frame.second)}==true
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if(accepted&&decoded!=null)onReport(decoded.report)
        return accepted
    }
    private fun decodeStorageFrame(bytes:ByteArray):Pair<ByteArray,String>?=runCatching{
        require(bytes.size in 6..ExtensionWorkerProtocol.MAX_STORAGE_FRAME)
        val size=java.nio.ByteBuffer.wrap(bytes).int
        require(size in 1..ExtensionSourceResult.MAX_RESULT_BYTES&&bytes.size-4-size in 1..ExtensionPrivateStorage.MAX_BYTES)
        val payload=bytes.copyOfRange(4,4+size)
        val staged=Charsets.UTF_8.newDecoder()
            .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
            .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes,4+size,bytes.size-4-size)).toString()
        payload to staged
    }.getOrNull()

    private suspend fun runGuarded(context:Context,registration:ExtensionExecutionRequest?,
        invoke:Boolean,consent:Consent?,snapshot:ByteArray?,configuration:ByteArray?,writable:Boolean,event:ByteArray?):ByteArray?=withContext(Dispatchers.Main.immediate){
        if(!mutex.tryLock())return@withContext null
        val session=registration?.session?:ExtensionWorkerProtocol.Session(UUID.randomUUID().toString().replace("-",""))
        if(!gate.begin(session)){
            mutex.unlock()
            return@withContext null
        }
        try{runSession(context,session,registration,invoke,consent,snapshot,configuration,writable,event)}finally{
            gate.cancel(session)
            mutex.unlock()
        }
    }

    private suspend fun runSession(context:Context,session:ExtensionWorkerProtocol.Session,
        registration:ExtensionExecutionRequest?,invoke:Boolean,consent:Consent?,snapshot:ByteArray?,configuration:ByteArray?,writable:Boolean,event:ByteArray?):ByteArray?{
        val app=context.applicationContext
        val result=CompletableDeferred<ByteArray?>()
        var remote:Messenger?=null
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
                    val payload=if(invoke)runCatching{
                        fields?.getByteArray(ExtensionWorkerProtocol.RESULT)?.takeIf{
                            it.size in 5..(ExtensionWorkerProtocol.REPORT_BYTES+if(snapshot!=null||writable)ExtensionWorkerProtocol.MAX_STORAGE_FRAME else ExtensionSourceResult.MAX_RESULT_BYTES)
                        }?.copyOf()
                    }.getOrNull() else ByteArray(0)
                    result.complete(if(consent?.current()!=false)payload else null)
                }
            }
            true
        })
        val connection=object:ServiceConnection{
            override fun onServiceConnected(name:ComponentName,binder:IBinder){
                if(result.isCompleted||remote!=null)return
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
                        snapshot?.let{putByteArray(ExtensionWorkerProtocol.STORAGE,it)}
                        configuration?.let{putByteArray(ExtensionWorkerProtocol.SETTINGS,it)}
                        if(writable)putBoolean(ExtensionWorkerProtocol.SETTINGS_WRITE,true)
                        event?.let{putByteArray(ExtensionWorkerProtocol.SETTING_EVENT,it)}
                    }
                    val target=Messenger(binder)
                    remote=target
                    if(consent==null)target.send(request)
                    else if(!consent.send{target.send(request)})result.complete(null)
                }catch(_:Exception){result.complete(null)}
            }
            override fun onServiceDisconnected(name:ComponentName){result.complete(null)}
            override fun onBindingDied(name:ComponentName){result.complete(null)}
            override fun onNullBinding(name:ComponentName){result.complete(null)}
        }
        val bound=try{
            app.bindService(Intent(app,ExtensionIsolationService::class.java),connection,Context.BIND_AUTO_CREATE)
        }catch(_:Exception){false}
        if(!bound)return null
        return try{withTimeoutOrNull(ExtensionWorkerProtocol.TIMEOUT_MS){result.await()}}
        finally{
            result.cancel()
            // Same sender and nonce; stale cancellation cannot stop a new job.
            remote?.let{target->
                runCatching{
                    val cancel=Message.obtain(null,ExtensionWorkerProtocol.CANCEL)
                    cancel.data=Bundle().apply{
                        putInt(ExtensionWorkerProtocol.PROTOCOL,session.version)
                        putString(ExtensionWorkerProtocol.NONCE,session.nonce)
                    }
                    target.send(cancel)
                }
            }
            runCatching{app.unbindService(connection)}
        }
    }
}
