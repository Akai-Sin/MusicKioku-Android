package io.github.akaisin.musickioku

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Google consent is explicit and scoped to read-only YouTube data.
 * This is authorization, not app sign-in or a persistent Google session.
 */
@Composable
internal fun YouTubeAuthorizationPanel(page:String,onOpen:(String)->Unit){
    val context=LocalContext.current
    val client=remember(context){Identity.getAuthorizationClient(context)}
    val scope=rememberCoroutineScope()
    val live=remember{java.util.concurrent.atomic.AtomicBoolean(true)}
    var token by remember{mutableStateOf<String?>(null)}
    var busy by remember{mutableStateOf(false)}
    var resolving by remember{mutableStateOf(false)}
    var failure by remember{mutableStateOf("")}
    var videos by remember{mutableStateOf(YouTubePages<YouTubeAccountLibrary.Video>())}
    var playlists by remember{mutableStateOf(YouTubePages<YouTubeAccountLibrary.Playlist>())}
    var selected by remember{mutableStateOf<YouTubeAccountLibrary.Playlist?>(null)}
    DisposableEffect(live){
        live.set(true)
        onDispose{live.set(false)}
    }

    fun fail(message:String){busy=false;resolving=false;failure=message}
    fun accept(result:AuthorizationResult){
        if(!live.get())return
        val access=result.accessToken
        if(result.hasResolution()||access.isNullOrBlank()||
            access.length>8192||access.any{it.code !in 33..126}||
            YouTubeAccountLibrary.SCOPE !in result.grantedScopes.orEmpty()){
            fail("Read-only YouTube permission was not granted.")
            return
        }
        token=access;busy=false;resolving=false;failure=""
    }
    val resolution=rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()){result->
        if(live.get()&&resolving){
            if(result.resultCode!=Activity.RESULT_OK)fail("Authorization cancelled.")
            else try{accept(client.getAuthorizationResultFromIntent(result.data))}
            catch(_:Exception){fail("Google authorization failed. Check OAuth configuration.")}
        }
    }
    fun connect(){
        if(busy||token!=null)return
        busy=true;failure=""
        try{
            val request=AuthorizationRequest.builder()
                .setRequestedScopes(listOf(Scope(YouTubeAccountLibrary.SCOPE))).build()
            client.authorize(request).addOnSuccessListener{result->
                if(live.get()&&busy){
                    if(result.hasResolution()){
                        val pending=result.pendingIntent
                        if(pending==null)fail("Authorization prompt unavailable.")
                        else try{
                            resolving=true
                            resolution.launch(IntentSenderRequest.Builder(pending.intentSender).build())
                        }catch(_:Exception){fail("Unable to open Google authorization.")}
                    }else accept(result)
                }
            }.addOnFailureListener{
                if(live.get())fail("Google authorization unavailable. Check Play services and OAuth setup.")
            }.addOnCanceledListener{
                if(live.get())fail("Authorization cancelled.")
            }
        }catch(_:Exception){fail("Google authorization unavailable.")}
    }
    fun clearLocal(){
        val old=token
        token=null;videos=YouTubePages();playlists=YouTubePages();selected=null;failure=""
        if(old!=null){
            busy=true
            try{
                client.clearToken(ClearTokenRequest.builder().setToken(old).build())
                    .addOnCompleteListener{task->
                        if(live.get()){
                            busy=false
                            if(!task.isSuccessful)failure="Local session cleared; Google token cache could not be cleared."
                        }
                    }
            }catch(_:Exception){fail("Local session cleared; Google token cache unavailable.")}
        }
    }
    fun load(refresh:Boolean=false){
        val access=token?:return
        if(busy)return
        val target=selected
        val listMode=page=="Playlists" && target==null
        val currentLoaded=if(listMode)playlists.loaded else videos.loaded
        val cursor=if(refresh || !currentLoaded)null else if(listMode)playlists.next else videos.next
        if(!refresh && currentLoaded && cursor==null)return
        busy=true;failure=""
        scope.launch{
            try{
                if(listMode){
                    val result=withContext(Dispatchers.IO){YouTubeAccountLibrary.playlists(access,cursor)}
                    if(live.get()&&token==access){
                        val base=if(refresh)YouTubePages() else playlists
                        playlists=base.append(cursor,result.rows,result.next)
                    }
                }else{
                    val result=withContext(Dispatchers.IO){
                        if(target==null)YouTubeAccountLibrary.liked(access,cursor)
                        else YouTubeAccountLibrary.items(access,target.id,cursor)
                    }
                    if(live.get()&&token==access&&selected==target){
                        val base=if(refresh)YouTubePages() else videos
                        videos=base.append(cursor,result.rows,result.next)
                    }
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){if(live.get())failure="YouTube library unavailable. Clear session and reconnect if authorization expired."}
            finally{if(live.get())busy=false}
        }
    }
    Text("YouTube account · read-only video library (not the full YouTube Music library).",
        style=MaterialTheme.typography.bodySmall)
    if(token==null){
        Button(enabled=!busy,onClick={connect()}){Text("Connect Google")}
        Text("Requires Google Play services and an Android OAuth client registered for this app's signing certificate.",
            style=MaterialTheme.typography.bodySmall)
    }else{
        Text("Read-only access granted.")
        Row{
            val loaded=if(page=="Playlists"&&selected==null)playlists.loaded else videos.loaded
            Button(enabled=!busy,onClick={load(refresh=loaded)}){Text(if(loaded)"Refresh" else "Load")}
            TextButton(enabled=!busy,onClick={clearLocal()}){Text("Clear session")}
        }
        Text("Up to 50 entries per page and 100 pages. Clear session removes the local token, not Google consent.",
            style=MaterialTheme.typography.bodySmall)
        val listMode=page=="Playlists"&&selected==null
        val loaded=if(listMode)playlists.loaded else videos.loaded
        val isEmpty=if(listMode)playlists.rows.isEmpty() else videos.rows.isEmpty()
        val previous=if(listMode)playlists.canPrevious else videos.canPrevious
        val next=if(listMode)playlists.canNext else videos.canNext
        if(selected!=null){
            TextButton(enabled=!busy,onClick={selected=null;videos=YouTubePages();failure=""}){Text("All playlists")}
            Text(selected!!.title,style=MaterialTheme.typography.titleMedium)
        }
        if(loaded&&isEmpty)Text("No available entries on this page.")
        LazyColumn(Modifier.fillMaxWidth().heightIn(max=360.dp)){
            itemsIndexed(if(listMode)playlists.rows else emptyList()){_,item->
                Row(Modifier.fillMaxWidth().padding(vertical=4.dp)){
                    Column(Modifier.weight(1f)){Text(item.title);Text(item.owner,style=MaterialTheme.typography.bodySmall)}
                    TextButton(enabled=!busy,onClick={selected=item;videos=YouTubePages();failure=""}){Text("Videos")}
                    TextButton(onClick={onOpen(item.url)}){Text("Open")}
                }
            }
            itemsIndexed(if(listMode)emptyList() else videos.rows){_,item->
                Row(Modifier.fillMaxWidth().padding(vertical=4.dp)){
                    Column(Modifier.weight(1f)){Text(item.title);Text(item.channel,style=MaterialTheme.typography.bodySmall)}
                    TextButton(onClick={onOpen(item.url)}){Text("Open")}
                }
            }
        }
        if(loaded)Row{
            TextButton(enabled=!busy&&previous,onClick={
                if(listMode)playlists=playlists.previous() else videos=videos.previous()
            }){Text("Previous")}
            TextButton(enabled=!busy&&next,onClick={
                if(listMode&&playlists.index+1<playlists.pages.size)playlists=playlists.cachedNext()
                else if(!listMode&&videos.index+1<videos.pages.size)videos=videos.cachedNext()
                else load()
            }){Text("Next")}
        }
    }
    if(busy)LinearProgressIndicator(Modifier.fillMaxWidth())
    if(failure.isNotBlank())Text(failure,color=MaterialTheme.colorScheme.error)
    TextButton(onClick={onOpen("https://myaccount.google.com/connections")}){Text("Manage Google access")}
}
