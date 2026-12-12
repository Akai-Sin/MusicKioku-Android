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
    var prepared by remember{mutableStateOf<ExtensionPackage.Prepared?>(null)}
    var installed by remember{mutableStateOf<List<ExtensionArchiveStore.Entry>>(emptyList())}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    var probeResult by remember{mutableStateOf<String?>(null)}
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
        try{installed=withContext(Dispatchers.IO){store.list()}}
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
        Text("Inspect and store a desktop extension ZIP. Stored packages are disabled; no scripts or network permissions.",
            style=MaterialTheme.typography.bodySmall)
        Row{
            OutlinedButton(enabled=!busy,onClick={picker.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream"))}){
                Text("Inspect extension")
            }
            TextButton(enabled=!busy,onClick={task{installed=withContext(Dispatchers.IO){store.list()}}}){
                Text("Verify")
            }
        }
        TextButton(enabled=!busy,onClick={task{
            probeResult=null
            probeResult=if(ExtensionIsolationProbe.run(context))
                "Isolation probe passed: separate UID, internet permission denied, QuickJS self-test."
            else "Isolation probe failed or timed out. Extensions remain disabled."
        }}){Text("Test isolated runtime")}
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
                }
                TextButton(enabled=!busy,onClick={removeEntry=entry}){Text("Remove")}
            }
        }
    }
    if(confirmInstall){
        val candidate=prepared
        AlertDialog(onDismissRequest={confirmInstall=false},
            title={Text("Store extension?")},
            text={Text("Store this exact reviewed ZIP in private app storage. It will remain disabled. No execution or permission is granted.")},
            confirmButton={TextButton(enabled=!busy&&candidate!=null,onClick={
                confirmInstall=false
                candidate?.let{selected->task{
                    installed=withContext(Dispatchers.IO){store.install(selected);store.list()}
                    prepared=null
                }}
            }){Text("Store disabled")}},
            dismissButton={TextButton(onClick={confirmInstall=false}){Text("Cancel")}})
    }
    removeEntry?.let{entry->
        AlertDialog(onDismissRequest={removeEntry=null},title={Text("Remove extension?")},
            text={Text(entry.preview?.name?:entry.id)},
            confirmButton={TextButton(enabled=!busy,onClick={
                removeEntry=null
                task{installed=withContext(Dispatchers.IO){store.remove(entry.fileName);store.list()}}
            }){Text("Remove")}},
            dismissButton={TextButton(onClick={removeEntry=null}){Text("Cancel")}})
    }
}
