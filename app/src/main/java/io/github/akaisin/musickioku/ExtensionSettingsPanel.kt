package io.github.akaisin.musickioku

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Draft configuration with separate explicit diagnostic event requests. */
@Composable
internal fun ExtensionSettingsPanel(editor:ExtensionSettings.Editor,busy:Boolean,
    onSave:(Map<String,String>)->Unit,onClose:()->Unit,
    canTest:Boolean,onTest:(String)->Unit,onSecret:(String)->Unit){
    var drafts by remember(editor){mutableStateOf(editor.values)}
    AlertDialog(onDismissRequest={if(!busy)onClose()},title={Text("Extension settings")},
        text={
            Column(Modifier.heightIn(max=460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("Configuration is private to this package. An explicit hook test may read or update ordinary values if you allow it. Use Manage secret only for declared secret fields; do not enter credentials into ordinary fields. Save drafts before testing events. Events are separate read-only diagnostics.",
                    style=MaterialTheme.typography.bodySmall)
                if(editor.definitions.isEmpty())Text("No settings declared.")
                editor.definitions.forEach{def->
                    key(def.key){
                        Text(def.label,style=MaterialTheme.typography.titleSmall)
                        if(def.description.isNotBlank())Text(def.description,style=MaterialTheme.typography.bodySmall)
                        val value=drafts[def.key].orEmpty()
                        when{
                            def.kind=="secret"->OutlinedButton(enabled=!busy&&drafts==editor.values,
                                onClick={onSecret(def.key)}){Text("Manage secret")}
                            def.kind=="button"->OutlinedButton(enabled=!busy&&canTest&&drafts==editor.values,
                                onClick={onTest(def.key)}){Text("Test button")}
                            !def.supported->Text("Not supported yet (${def.kind}).",style=MaterialTheme.typography.bodySmall)
                            def.kind=="toggle"->Switch(checked=value=="true",enabled=!busy,
                                onCheckedChange={drafts=drafts+(def.key to it.toString())})
                            def.kind=="choice"->{
                                var expanded by remember{mutableStateOf(false)}
                                Box{
                                    OutlinedButton(enabled=!busy,onClick={expanded=true}){Text(value)}
                                    DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}){
                                        def.options.forEach{option->
                                            DropdownMenuItem(text={Text(option)},onClick={
                                                drafts=drafts+(def.key to option);expanded=false
                                            })
                                        }
                                    }
                                }
                            }
                            else->OutlinedTextField(value=value,onValueChange={if(it.length<=1024)drafts=drafts+(def.key to it)},
                                enabled=!busy,singleLine=true,label={Text(def.key)},
                                isError=!ExtensionSettings.valid(def,value),modifier=Modifier.fillMaxWidth())
                        }
                        if(def.supported)TextButton(enabled=!busy&&canTest&&drafts==editor.values,
                            onClick={onTest(def.key)}){Text("Test saved setting event")}
                    }
                }
            }
        },
        confirmButton={TextButton(enabled=!busy&&editor.definitions.filter{it.supported}.all{
            ExtensionSettings.valid(it,drafts[it.key].orEmpty())
        },onClick={onSave(drafts.toMap())}){Text("Save")}},
        dismissButton={TextButton(enabled=!busy,onClick=onClose){Text("Cancel")}})
}
