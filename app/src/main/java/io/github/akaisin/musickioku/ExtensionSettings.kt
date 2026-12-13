package io.github.akaisin.musickioku

import org.json.JSONObject
import org.json.JSONTokener
import java.io.File

/** Host-side editor for a conservative subset of desktop SettingDef.
 * Secret/unknown definitions cannot be edited or dispatched. Buttons may
 * be explicitly tested without activating the extension. Only approved
 * ordinary-value snapshots are transferred to the isolated worker. */
internal class ExtensionSettings(root:File,private val archives:ExtensionArchiveStore){
    data class Definition(val key:String,val kind:String,val label:String,
        val description:String,val options:List<String>,val defaultValue:String?,val supported:Boolean)
    data class Editor internal constructor(val entry:ExtensionArchiveStore.Entry,
        val definitions:List<Definition>,val values:Map<String,String>,
        internal val base:ExtensionPrivateStorage.Snapshot)
    private val store=ExtensionPrivateStorage(root)
    private fun namespace(entry:ExtensionArchiveStore.Entry)=
        ExtensionPrivateStorage.Namespace.of(entry.id,entry.sha256)

    fun open(entry:ExtensionArchiveStore.Entry):Editor{
        val defs=ExtensionPackage.settings(archives.verifiedSnapshot(entry))
        val base=store.snapshot(namespace(entry))
        val saved=JSONObject(base.json)
        val values=linkedMapOf<String,String>()
        for(def in defs.filter{it.supported}){
            val raw=saved.opt(def.key) as? String
            val decoded=raw?.let{runCatching{
                val tok=JSONTokener(it)
                val value=tok.nextValue()
                require(tok.nextClean()=='\u0000')
                when(value){
                    is Boolean->value.toString()
                    is String->value
                    else->error("Invalid setting")
                }
            }.getOrNull()}
            values[def.key]=decoded?.takeIf{valid(def,it)}?:checkNotNull(def.defaultValue)
        }
        return Editor(entry,defs,values.toMap(),base)
    }

    fun save(editor:Editor,drafts:Map<String,String>):Boolean{
        val defs=ExtensionPackage.settings(archives.verifiedSnapshot(editor.entry))
        require(defs==editor.definitions)
        val supported=defs.filter{it.supported}
        require(drafts.keys==supported.map{it.key}.toSet())
        val staged=JSONObject()
        for(def in supported){
            val value=drafts.getValue(def.key)
            require(valid(def,value)){"Invalid setting value."}
            // Desktop persists toggle as bool and text/choice/number as strings.
            val json=if(def.kind=="toggle")value else JSONObject.quote(value)
            staged.put(def.key,json)
        }
        return store.commit(namespace(editor.entry),editor.base,staged.toString())
    }

    /** Only declared, supported ordinary values; no secret/button defaults,
     * no raw persisted storage, no file paths. */
    fun diagnosticSnapshot(entry:ExtensionArchiveStore.Entry):String{
        return diagnosticSnapshot(open(entry))
    }

    fun diagnosticSnapshot(editor:Editor):String{
        val obj=JSONObject()
        for(def in editor.definitions.filter{it.supported}){
            val value=editor.values.getValue(def.key)
            require(valid(def,value))
            obj.put(def.key,if(def.kind=="toggle")value=="true" else value)
        }
        return obj.toString().also{
            require(it.toByteArray(Charsets.UTF_8).size in 1..ExtensionPrivateStorage.MAX_BYTES)
        }
    }

    /** Desktop setting event shape; value always comes from the verified
     * saved editor, never an arbitrary caller-supplied value or secret. */
    fun diagnosticEvent(editor:Editor,key:String):String{
        val def=editor.definitions.singleOrNull{it.key==key}?:error("Unknown setting")
        require(def.supported||def.kind=="button")
        val value:Any=if(def.kind=="button")JSONObject.NULL else {
            val saved=editor.values.getValue(key)
            require(valid(def,saved))
            if(def.kind=="toggle")saved=="true" else saved
        }
        return JSONObject().put("key",key).put("value",value)
            .put("pressed",def.kind=="button").toString().also{
                require(it.toByteArray(Charsets.UTF_8).size in 1..8192)
            }
    }

    /** Validate the complete staged scalar object against the exact editor
     * definitions. Never accept extra keys or coerce a script's JSON types. */
    fun commitDiagnostic(editor:Editor,staged:String):Boolean{
        require(staged.toByteArray(Charsets.UTF_8).size in 1..ExtensionPrivateStorage.MAX_BYTES)
        val text=staged.trim()
        require(text.startsWith("{")&&text.endsWith("}"))
        var quoted=false;var escaped=false
        for(c in text.substring(1,text.lastIndex)){
            if(quoted){
                if(escaped)escaped=false else if(c=='\\')escaped=true else if(c=='"')quoted=false
            }else if(c=='"')quoted=true else require(c !in "{}[]"&&c!='\u0000')
        }
        require(!quoted&&!escaped)
        val tok=JSONTokener(text)
        val obj=tok.nextValue() as? JSONObject?:error("Invalid settings object")
        require(tok.nextClean()=='\u0000')
        val defs=editor.definitions.filter{it.supported}
        require(obj.keys().asSequence().toSet()==defs.map{it.key}.toSet())
        val drafts=defs.associate{def->
            val raw=obj.opt(def.key)
            val value=if(def.kind=="toggle")(raw as? Boolean?:error("Invalid toggle")).toString()
                else raw as? String?:error("Invalid setting type")
            require(valid(def,value))
            def.key to value
        }
        // Even unchanged state must still match the original editor revision.
        return save(editor,drafts)
    }

    fun clear(entry:ExtensionArchiveStore.Entry):Boolean=store.clear(namespace(entry))

    companion object{
        private val keyPattern=Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}")
        private val numeric=Regex("-?(?:[0-9]+(?:\\.[0-9]+)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")
        private fun bounded(value:String,max:Int)=value.length<=max&&
            value.toByteArray(Charsets.UTF_8).size<=max*4&&value.none{it.isISOControl()}
        fun valid(def:Definition,value:String):Boolean{
            if(!def.supported||!bounded(value,1024))return false
            return when(def.kind){
                "toggle"->value=="true"||value=="false"
                "choice"->value in def.options
                "text"->true
                "number"->value.isEmpty()||(value.length<=64&&numeric.matches(value)&&value.toDoubleOrNull()?.isFinite()==true)
                else->false
            }
        }
        internal fun definitions(manifest:JSONObject):List<Definition>{
            val array=manifest.optJSONArray("settings")?:return emptyList()
            require(array.length()<=128)
            val seen=HashSet<String>()
            return (0 until array.length()).map{index->
                val obj=array.getJSONObject(index)
                val key=obj.opt("key") as? String?:error("Invalid setting key")
                val kind=obj.opt("type") as? String?:error("Invalid setting type")
                val label=obj.opt("label") as? String?:error("Invalid setting label")
                require(keyPattern.matches(key)&&seen.add(key)&&label.isNotBlank()&&bounded(label,200)&&bounded(kind,64))
                val description=(obj.opt("description") as? String).orEmpty().take(1000)
                val supported=kind in setOf("toggle","choice","text","number")
                val options=if(kind=="choice"){
                    val arr=obj.optJSONArray("options")?:error("Choice options missing")
                    require(arr.length() in 1..64)
                    (0 until arr.length()).map{
                        val value=arr.opt(it) as? String?:error("Invalid choice")
                        require(value.isNotEmpty()&&bounded(value,256));value
                    }.also{require(it.distinct().size==it.size)}
                }else emptyList()
                val raw=obj.opt("default")
                val default=if(!supported)null else when(kind){
                    "toggle"->if(raw==null||raw==JSONObject.NULL)"false" else (raw as? Boolean?:error("Invalid toggle default")).toString()
                    "choice"->if(raw==null||raw==JSONObject.NULL)options.first() else raw as? String?:error("Invalid choice default")
                    "number"->when(raw){
                        null,JSONObject.NULL->""
                        is Number,is String->raw.toString()
                        else->error("Invalid number default")
                    }
                    else->if(raw==null||raw==JSONObject.NULL)"" else raw as? String?:error("Invalid text default")
                }
                val def=Definition(key,kind,label,description,options,default,supported)
                require(!supported||valid(def,checkNotNull(default))){"Invalid default."}
                def
            }
        }
    }
}
