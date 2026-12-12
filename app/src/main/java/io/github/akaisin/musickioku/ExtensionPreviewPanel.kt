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

@Composable
internal fun ExtensionPreviewPanel(){
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var preview by remember{mutableStateOf<ExtensionPackage.Preview?>(null)}
    var busy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null&&!busy){
            busy=true;error="";preview=null
            scope.launch{
                try{
                    preview=withContext(Dispatchers.IO){
                        context.contentResolver.openInputStream(uri)?.use{ExtensionPackage.inspect(it)}
                            ?:error("Could not open extension package.")
                    }
                }catch(e:CancellationException){throw e}
                catch(_:Exception){error="Invalid or unsupported extension ZIP. Check manifest, paths and package size."}
                finally{busy=false}
            }
        }
    }
    Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        Text("Extensions",style=MaterialTheme.typography.titleMedium)
        Text("Inspect a desktop extension ZIP. Preview only: no installation, execution or network permission.",
            style=MaterialTheme.typography.bodySmall)
        OutlinedButton(enabled=!busy,onClick={picker.launch(arrayOf("application/zip","application/x-zip-compressed","application/octet-stream"))}){
            Text("Inspect extension")
        }
        if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(error.isNotBlank())Text(error,color=MaterialTheme.colorScheme.error)
        preview?.let{item->
            Text(item.name,style=MaterialTheme.typography.titleSmall)
            Text(item.id,style=MaterialTheme.typography.bodySmall)
            if(item.author.isNotBlank())Text("Author: ${item.author}")
            if(item.description.isNotBlank())Text(item.description,maxLines=4)
            Text("Entry: ${item.main} · ${item.fileCount} files · ${item.settingsCount} settings",
                style=MaterialTheme.typography.bodySmall)
            Text(if(item.legacyHooks)"No declared hooks (legacy manifest; review required)."
                else "Declared hooks: ${item.hooks.joinToString(", ")}",style=MaterialTheme.typography.bodySmall,maxLines=5)
            Text("Not installed · no permissions granted.",style=MaterialTheme.typography.bodySmall)
            TextButton(onClick={preview=null}){Text("Clear preview")}
        }
    }
}
