package io.github.akaisin.musickioku

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Explicit manual host approval; never asks the extension to suggest hosts. */
@Composable
internal fun ExtensionHttpPermissionsPanel(entry:ExtensionArchiveStore.Entry,hosts:List<String>,
    busy:Boolean,onGrant:(String)->Unit,onRevoke:(String)->Unit,onClose:()->Unit){
    var input by remember(entry.fileName){mutableStateOf("")}
    val canonical=ExtensionHttpPolicy.canonicalHost(input)
    AlertDialog(onDismissRequest={if(!busy)onClose()},title={Text("HTTPS permissions")},
        text={Column(Modifier.heightIn(max=460.dp).verticalScroll(rememberScrollState()),
            verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text(entry.preview?.name?:entry.id,style=MaterialTheme.typography.titleSmall)
            Text("Approvals apply only to this exact package digest. Future requests are limited to HTTPS GET/HEAD on port 443. No wildcard, account access, credentials or redirects. No network requests are enabled yet.",
                style=MaterialTheme.typography.bodySmall)
            Text("Approved hosts: "+hosts.size+"/"+ExtensionHttpPolicy.MAX_APPROVED_HOSTS)
            if(hosts.isEmpty())Text("No HTTPS hosts approved.",style=MaterialTheme.typography.bodySmall)
            hosts.forEach{host->
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    Text(host,Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
                    TextButton(enabled=!busy,onClick={onRevoke(host)}){Text("Revoke")}
                }
            }
            OutlinedTextField(value=input,onValueChange={if(it.length<=253)input=it},
                enabled=!busy&&hosts.size<ExtensionHttpPolicy.MAX_APPROVED_HOSTS,
                label={Text("Exact hostname")},placeholder={Text("api.example.com")},
                singleLine=true,isError=input.isNotEmpty()&&canonical==null,
                modifier=Modifier.fillMaxWidth())
            if(canonical!=null)Text("Scope: https://"+canonical+":443",style=MaterialTheme.typography.bodySmall)
            Text("Only approve a service you trust and are authorized to access. An approved host does not activate the extension.",
                style=MaterialTheme.typography.bodySmall)
        }},
        confirmButton={TextButton(enabled=!busy&&canonical!=null&&canonical !in hosts&&
            hosts.size<ExtensionHttpPolicy.MAX_APPROVED_HOSTS,onClick={
                canonical?.let{onGrant(it)}
            }){Text("Record host approval")}},
        dismissButton={TextButton(enabled=!busy,onClick=onClose){Text("Close")}})
}
