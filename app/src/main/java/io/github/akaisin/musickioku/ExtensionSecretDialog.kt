package io.github.akaisin.musickioku

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy

/** Never preload, reveal or persist a plaintext draft in saved instance state. */
@Composable
internal fun ExtensionSecretDialog(field:String,stored:Boolean,busy:Boolean,
    onSave:(String)->Unit,onDelete:()->Unit,onClose:()->Unit){
    var draft by remember(field){mutableStateOf("")}
    AlertDialog(onDismissRequest={if(!busy)onClose()},
        properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
        title={Text("Manage extension secret")},
        text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text(field,style=MaterialTheme.typography.titleSmall)
            Text(if(stored)"An encrypted record exists. Enter a new value to replace it."
                else "No encrypted record stored.")
            Text("Stored locally using Android Keystore. Not shared with scripts or accounts. Use only a credential intended for this extension.",
                style=MaterialTheme.typography.bodySmall)
            OutlinedTextField(value=draft,onValueChange={if(it.length<=ExtensionSecretCrypto.MAX_SECRET_BYTES)draft=it},
                enabled=!busy,singleLine=true,label={Text("New secret")},
                visualTransformation=PasswordVisualTransformation(),
                keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password),
                modifier=Modifier.fillMaxWidth())
            if(stored)TextButton(enabled=!busy,onClick={draft="";onDelete()}){Text("Delete stored secret")}
        }},
        confirmButton={TextButton(enabled=!busy&&ExtensionSecretCrypto.valid(draft),onClick={
            val value=draft
            draft=""
            onSave(value)
        }){Text("Save encrypted")}},
        dismissButton={TextButton(enabled=!busy,onClick={draft="";onClose()}){Text("Cancel")}})
}
