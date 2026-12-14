package io.github.akaisin.musickioku

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun ExtensionPreviewPanel(){
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    val store=remember(context){ExtensionArchiveStore(File(context.noBackupFilesDir,"extension-packages"))}
    val capabilities=remember(context,store){ExtensionCapabilityStore(context,store)}
    val privateStorage=remember(context){ExtensionPrivateStorage(File(context.noBackupFilesDir,"extension-storage"))}
    val settingsStore=remember(context,store){ExtensionSettings(File(context.noBackupFilesDir,"extension-settings"),store)}
    val secretVault=remember(context,store){ExtensionSecretVault(File(context.noBackupFilesDir,"extension-secrets"),store)}
    var secretEditor by remember{mutableStateOf<Triple<ExtensionArchiveStore.Entry,String,Boolean>?>(null)}
    var settingsEditor by remember{mutableStateOf<ExtensionSettings.Editor?>(null)}
    var eventReview by remember{mutableStateOf<Pair<ExtensionArchiveStore.Entry,String>?>(null)}
    var httpEditor by remember{mutableStateOf<Pair<ExtensionArchiveStore.Entry,List<String>>?>(null)}
    var storageApprovals by remember{mutableStateOf<Set<String>>(emptySet())}
    var storageReview by remember{mutableStateOf<ExtensionArchiveStore.Entry?>(null)}
    var storageClear by remember{mutableStateOf<ExtensionArchiveStore.Entry?>(null)}
    var approvals by remember{mutableStateOf<Set<String>>(emptySet())}
    var consentEntry by remember{mutableStateOf<ExtensionArchiveStore.Entry?>(null)}
    var registrationEntry by remember{mutableStateOf<ExtensionArchiveStore.Entry?>(null)}
    var invokeTest by remember{mutableStateOf(false)}
    var includeSettings by remember{mutableStateOf(false)}
    var writeSettings by remember{mutableStateOf(false)}
    var requestStatus by remember{mutableStateOf<Pair<String,String>?>(null)}
    var prepared by remember{mutableStateOf<ExtensionPackage.Prepared?>(null)}
    var installed by remember{mutableStateOf<List<ExtensionArchiveStore.Entry>>(emptyList())}
    suspend fun reload(){
        val snapshot=withContext(Dispatchers.IO){
            val entries=store.list()
            Triple(entries,entries.filter(capabilities::approved).map{it.fileName}.toSet(),
                entries.filter(capabilities::storageApproved).map{it.fileName}.toSet())
        }
        installed=snapshot.first
        approvals=snapshot.second
        storageApprovals=snapshot.third
        requestStatus=null
    }
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    var probeResult by remember{mutableStateOf<String?>(null)}
    var probeJob by remember{mutableStateOf<kotlinx.coroutines.Job?>(null)}
    var hookJob by remember{mutableStateOf<kotlinx.coroutines.Job?>(null)}
    var activeHookFile by remember{mutableStateOf<String?>(null)}
    var confirmInstall by remember{mutableStateOf(false)}
    var removeEntry by remember{mutableStateOf<ExtensionArchiveStore.Entry?>(null)}
    fun task(work:suspend ()->Unit){
        if(busy)return
        busy=true;error=""
        scope.launch{
            try{work()}
            catch(e:CancellationException){throw e}
            catch(_:Exception){error="Extension operation failed. Check package integrity, storage limits and duplicate IDs."}
            finally{busy=false}
        }
    }
    LaunchedEffect(store){
        busy=true
        try{reload()}
        catch(e:CancellationException){throw e}
        catch(_:Exception){error="Extension storage unavailable."}
        finally{busy=false}
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null&&!busy){
            prepared=null
            task{
                prepared=withContext(Dispatchers.IO){
                    context.contentResolver.openInputStream(uri)?.use{ExtensionPackage.prepare(it)}
                        ?:error("Could not open extension package.")
                }
            }
        }
    }
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text("Extensions",style=MaterialTheme.typography.titleMedium)
        Text("Inspect and store a desktop extension ZIP. Stored packages are disabled. Approved packages can be checked once in the isolated runtime. HTTPS approvals can be recorded but networking is not enabled.",
            style=MaterialTheme.typography.bodySmall)
        Row{
            OutlinedButton(enabled=!busy,onClick={picker.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream"))}){
                Text("Inspect extension")
            }
            TextButton(enabled=!busy,onClick={task{reload()}}){
                Text("Verify")
            }
        }
        Row{
            TextButton(enabled=!busy,onClick={
                busy=true;error="";probeResult=null
                probeJob=scope.launch{
                    try{
                        probeResult=if(ExtensionIsolationProbe.run(context))
                            "Isolation probe passed: separate UID, denied Internet, correlated QuickJS response."
                        else "Isolation probe failed or timed out. Extensions remain disabled."
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){probeResult="Isolation probe failed."}
                    finally{busy=false;probeJob=null}
                }
            }){Text("Test isolated runtime")}
            if(probeJob!=null)TextButton(onClick={
                probeResult="Diagnostic cancelled. Extensions remain disabled."
                probeJob?.cancel()
            }){Text("Cancel")}
        }
        if(hookJob!=null)TextButton(onClick={
            activeHookFile?.let{requestStatus=it to "Hook diagnostic cancelled. Result discarded."}
            hookJob?.cancel()
        }){Text("Cancel hook test")}
        probeResult?.let{Text(it,style=MaterialTheme.typography.bodySmall)}
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        prepared?.let{candidate->
            val item=candidate.preview
            Text(item.name,style=MaterialTheme.typography.titleSmall)
            Text(item.id,style=MaterialTheme.typography.bodySmall)
            if(item.author.isNotBlank())Text("Author: ${item.author}")
            if(item.description.isNotBlank())Text(item.description,maxLines=4)
            Text("Entry: ${item.main} · ${item.fileCount} files · ${item.settingsCount} settings",
                style=MaterialTheme.typography.bodySmall)
            Text(if(item.legacyHooks)"No declared hooks (legacy manifest; review required)."
                else "Declared hooks: ${item.hooks.joinToString(", ")}",style=MaterialTheme.typography.bodySmall,maxLines=5)
            Text("SHA-256: ${candidate.sha256}",style=MaterialTheme.typography.bodySmall)
            Text("Hash identifies these bytes; publisher identity is unverified.",style=MaterialTheme.typography.bodySmall)
            Row{
                Button(enabled=!busy,onClick={confirmInstall=true}){Text("Store disabled")}
                TextButton(enabled=!busy,onClick={prepared=null}){Text("Clear preview")}
            }
        }
        if(installed.isEmpty())Text("No stored extensions.",style=MaterialTheme.typography.bodySmall)
        installed.forEach{entry->
            HorizontalDivider()
            Row(Modifier.fillMaxWidth()){
                Column(Modifier.weight(1f)){
                    Text(entry.preview?.name?:entry.id)
                    Text(if(entry.preview!=null)"Stored · integrity verified · disabled" else "Integrity check failed · unavailable",
                        color=if(entry.preview==null)MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                        style=MaterialTheme.typography.bodySmall)
                    Text(entry.sha256,style=MaterialTheme.typography.bodySmall)
                    if((entry.preview?.settingsCount?:0)>0)TextButton(enabled=!busy,onClick={task{
                        settingsEditor=withContext(Dispatchers.IO){settingsStore.open(entry)}
                    }}){Text("Configure")}
                    val eligible=ExtensionCapabilityPolicy.key(entry,ExtensionCapabilityPolicy.AUDIO_SOURCE)!=null
                    if(eligible){
                        val approved=entry.fileName in approvals
                        Text(if(approved)"Audio source hook: reviewed approval (inactive)" else "Audio source hook: not approved",
                            style=MaterialTheme.typography.bodySmall)
                        TextButton(enabled=!busy,onClick={
                            if(approved)task{withContext(Dispatchers.IO){capabilities.revoke(entry.id)};reload()}
                            else consentEntry=entry
                        }){Text(if(approved)"Revoke approval" else "Review capability")}
                        if(approved)TextButton(enabled=!busy,onClick={task{
                            requestStatus=null
                            val status=withContext(Dispatchers.IO){
                                val request=capabilities.prepareRequest(entry)
                                check(request.stillApproved(store,entry,capabilities::approved))
                                "Request ready: ${request.scriptSize} bytes; verified package and capability. Not executed."
                            }
                            requestStatus=entry.fileName to status
                        }}){Text("Validate execution request")}
                        if(approved){
                            TextButton(enabled=!busy,onClick={task{
                                httpEditor=entry to withContext(Dispatchers.IO){
                                    store.verifiedSnapshot(entry)
                                    capabilities.httpHosts(entry)
                                }
                            }}){Text("HTTPS permissions")}
                            val storageApproved=entry.fileName in storageApprovals
                            Text(if(storageApproved)"Private storage: approved for hook tests" else "Private storage: not approved",
                                style=MaterialTheme.typography.bodySmall)
                            TextButton(enabled=!busy,onClick={
                                if(storageApproved)task{withContext(Dispatchers.IO){capabilities.revokeStorage(entry)};reload()}
                                else storageReview=entry
                            }){Text(if(storageApproved)"Revoke storage approval" else "Review storage capability")}
                            TextButton(enabled=!busy,onClick={invokeTest=false;includeSettings=false;writeSettings=false;registrationEntry=entry}){
                                Text("Test hook registration")
                            }
                            TextButton(enabled=!busy,onClick={invokeTest=true;includeSettings=false;writeSettings=false;registrationEntry=entry}){
                                Text("Test hook invocation")
                            }
                        }
                        requestStatus?.takeIf{it.first==entry.fileName}?.let{
                            Text(it.second,style=MaterialTheme.typography.bodySmall)
                        }
                    }else Text("No supported declared capability. Denied by default.",style=MaterialTheme.typography.bodySmall)
                }
                Column{
                    TextButton(enabled=!busy,onClick={removeEntry=entry}){Text("Remove")}
                    TextButton(enabled=!busy,onClick={storageClear=entry}){Text("Clear data")}
                }
            }
        }
    }
    httpEditor?.let{(entry,hosts)->
        ExtensionHttpPermissionsPanel(entry,hosts,busy,onGrant={host->
            httpEditor=null
            task{
                withContext(Dispatchers.IO){capabilities.approveHttpHost(entry,host)}
                reload()
                httpEditor=entry to withContext(Dispatchers.IO){capabilities.httpHosts(entry)}
            }
        },onRevoke={host->
            httpEditor=null
            task{
                withContext(Dispatchers.IO){capabilities.revokeHttpHost(entry,host)}
                reload()
                httpEditor=entry to withContext(Dispatchers.IO){capabilities.httpHosts(entry)}
            }
        },onClose={httpEditor=null})
    }
    settingsEditor?.let{editor->
        ExtensionSettingsPanel(editor,busy,onSave={drafts->task{
            val saved=withContext(Dispatchers.IO){
                capabilities.changeSettings(editor.entry){settingsStore.save(editor,drafts)}
            }
            check(saved){"Settings changed; reopen editor."}
            settingsEditor=null
        }},onClose={settingsEditor=null},canTest=editor.entry.fileName in approvals,onTest={key->
            eventReview=editor.entry to key
            settingsEditor=null
        },onSecret={field->task{
            val stored=withContext(Dispatchers.IO){secretVault.has(editor.entry,field)}
            settingsEditor=null
            secretEditor=Triple(editor.entry,field,stored)
        }})
    }
    secretEditor?.let{(entry,field,stored)->
        ExtensionSecretDialog(field,stored,busy,onSave={value->
            secretEditor=null
            task{withContext(Dispatchers.IO){
                capabilities.changeSettings(entry){secretVault.save(entry,field,value)}
            }}
        },onDelete={
            secretEditor=null
            task{withContext(Dispatchers.IO){
                capabilities.changeSettings(entry){secretVault.remove(entry,field)}
            }}
        },onClose={secretEditor=null})
    }
    eventReview?.let{(entry,key)->
        AlertDialog(onDismissRequest={eventReview=null},title={Text("Run setting event test?")},
            text={Text("Send this declared setting event and saved ordinary configuration to the reviewed extension in a fresh isolated runtime. No storage writes, configuration writes, network, credentials or playback. The package stays disabled.")},
            confirmButton={TextButton(enabled=!busy,onClick={
                eventReview=null
                if(!busy){
                    busy=true;error="";requestStatus=null;activeHookFile=entry.fileName
                    hookJob=scope.launch{
                        try{
                            var report:ExtensionDiagnosticReport?=null
                            val ok=ExtensionIsolationProbe.checkRegistration(context,store,capabilities,entry,
                                invoke=true,includeSettings=true,eventKey=key,onReport={report=it})
                            requestStatus=entry.fileName to if(ok)"Setting event handled. Extension not activated."+report?.summary().orEmpty()
                                else "Event unhandled, invalid, timed out or approval changed."
                        }catch(e:CancellationException){throw e}
                        catch(_:Exception){requestStatus=entry.fileName to "Setting event test failed."}
                        finally{busy=false;hookJob=null;activeHookFile=null}
                    }
                }
            }){Text("Run event test")}},
            dismissButton={TextButton(onClick={eventReview=null}){Text("Cancel")}})
    }
    if(confirmInstall){
        val candidate=prepared
        AlertDialog(onDismissRequest={confirmInstall=false},
            title={Text("Store extension?")},
            text={Text("Store this exact reviewed ZIP in private app storage. It will remain disabled. No execution or permission is granted.")},
            confirmButton={TextButton(enabled=!busy&&candidate!=null,onClick={
                confirmInstall=false
                candidate?.let{selected->task{
                    withContext(Dispatchers.IO){
                        val saved=store.install(selected)
                        capabilities.revoke(saved.id)
                    }
                    reload()
                    prepared=null
                }}
            }){Text("Store disabled")}},
            dismissButton={TextButton(onClick={confirmInstall=false}){Text("Cancel")}})
    }
    registrationEntry?.let{entry->
        val invoke=invokeTest
        AlertDialog(onDismissRequest={registrationEntry=null},title={Text(if(invoke)"Run isolated hook test?" else "Run isolated registration check?")},
            text={Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                Text(if(invoke)"Run the reviewed script and call audio.source once with a fixed synthetic track. No real song metadata, network, general file or account access. The bounded result is validated and discarded. Only log count and status presence are reported; no log/status text. If private storage is approved, a successful test may save its staged changes. No playback or activation."
                else "Run only the entry script of this reviewed package once in the isolated QuickJS process. No song metadata, network, files or account access. Check registration only; do not invoke the hook or enable playback.")
                if(invoke&&(entry.preview?.settingsCount?:0)>0){
                    Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                        Checkbox(checked=includeSettings,onCheckedChange={includeSettings=it;if(!it)writeSettings=false},enabled=!busy)
                        Text("Allow configuration for this test")
                    }
                    if(includeSettings){
                        Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                            Checkbox(checked=writeSettings,onCheckedChange={writeSettings=it},enabled=!busy)
                            Text("Allow this test to save configuration changes")
                        }
                        Text("Write mode disables private storage for this test. Only valid declared settings may be saved.",style=MaterialTheme.typography.bodySmall)
                    }
                    Text("Ordinary text, number, choice and toggle values only. Do not put passwords or tokens in ordinary fields.",style=MaterialTheme.typography.bodySmall)
                }
            }},
            confirmButton={TextButton(enabled=!busy,onClick={
                val readSettings=invoke&&includeSettings
                val saveSettings=readSettings&&writeSettings
                includeSettings=false
                writeSettings=false
                registrationEntry=null
                if(!busy){
                    busy=true;error="";requestStatus=null;activeHookFile=entry.fileName
                    hookJob=scope.launch{
                        try{
                            var report:ExtensionDiagnosticReport?=null
                            val ok=ExtensionIsolationProbe.checkRegistration(context,store,capabilities,entry,invoke,readSettings,saveSettings,onReport={report=it})
                            requestStatus=entry.fileName to if(ok){
                                if(invoke)"Synthetic hook test passed: valid result or no source. Result discarded."+report?.summary().orEmpty()
                                else "Audio source hook registered in isolated runtime. Not activated."
                            }else "Hook check failed, invalid result, timeout or approval changed. Not activated."
                        }catch(e:CancellationException){throw e}
                        catch(_:Exception){requestStatus=entry.fileName to "Hook check failed. Not activated."}
                        finally{busy=false;hookJob=null;activeHookFile=null}
                    }
                }
            }){Text("Run check")}},
            dismissButton={TextButton(onClick={registrationEntry=null}){Text("Cancel")}})
    }
    consentEntry?.let{entry->
        AlertDialog(onDismissRequest={consentEntry=null},title={Text("Review audio source capability")},
            text={Text("Record approval for the declared audio.source hook in this exact package. In a future runtime it may receive track metadata to suggest an authorized audio source. This does not activate the extension or grant network, file or account access. A different package requires new approval.")},
            confirmButton={TextButton(enabled=!busy,onClick={
                consentEntry=null
                task{withContext(Dispatchers.IO){capabilities.approve(entry)};reload()}
            }){Text("Record approval")}},
            dismissButton={TextButton(onClick={consentEntry=null}){Text("Cancel")}})
    }
    storageReview?.let{entry->
        AlertDialog(onDismissRequest={storageReview=null},title={Text("Review private storage capability")},
            text={Text("Approve up to 64 KiB of private key/value data for this exact extension package. This does not grant access to files, other extensions, or accounts. An explicit synthetic hook test may read and update this private data after a valid result.")},
            confirmButton={TextButton(enabled=!busy,onClick={
                storageReview=null
                task{withContext(Dispatchers.IO){capabilities.approveStorage(entry)};reload()}
            }){Text("Record approval")}},
            dismissButton={TextButton(onClick={storageReview=null}){Text("Cancel")}})
    }
    storageClear?.let{entry->
        AlertDialog(onDismissRequest={storageClear=null},title={Text("Clear extension data?")},
            text={Text("Delete private key/value data for this exact package. The ZIP will remain stored.")},
            confirmButton={TextButton(enabled=!busy,onClick={
                storageClear=null
                task{withContext(Dispatchers.IO){
                    privateStorage.clear(ExtensionPrivateStorage.Namespace.of(entry.id,entry.sha256))
                };reload()}
            }){Text("Clear data")}},
            dismissButton={TextButton(onClick={storageClear=null}){Text("Cancel")}})
    }
    removeEntry?.let{entry->
        AlertDialog(onDismissRequest={removeEntry=null},title={Text("Remove extension?")},
            text={Text((entry.preview?.name?:entry.id)+" and its private key/value data, configuration and encrypted secrets.")},
            confirmButton={TextButton(enabled=!busy,onClick={
                removeEntry=null
                task{
                    withContext(Dispatchers.IO){
                        capabilities.revoke(entry.id)
                        privateStorage.clear(ExtensionPrivateStorage.Namespace.of(entry.id,entry.sha256))
                        settingsStore.clear(entry)
                        secretVault.clear(entry)
                        store.remove(entry.fileName)
                    }
                    reload()
                }
            }){Text("Remove")}},
            dismissButton={TextButton(onClick={removeEntry=null}){Text("Cancel")}})
    }
}
