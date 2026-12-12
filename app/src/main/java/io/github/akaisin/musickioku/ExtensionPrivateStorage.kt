package io.github.akaisin.musickioku

import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Host-only private JSON key/value persistence. Never give the worker
 * a file path or use a script-controlled key as a path. */
internal class ExtensionPrivateStorage(private val root:File){
    class Namespace private constructor(val id:String,val digest:String){
        internal val fileName:String get()="$id.$digest.json"
        companion object{
            fun of(id:String,digest:String):Namespace{
                require(id.matches(Regex("[a-z0-9_][a-z0-9_.-]{0,127}"))&&!id.contains(".."))
                require(digest.matches(Regex("[0-9a-f]{64}")))
                return Namespace(id,digest)
            }
        }
    }
    private fun validateKey(key:String){
        require(key.length in 1..128&&key.none{it.isISOControl()})
        require(key.toByteArray(Charsets.UTF_8).size<=256)
    }
    private fun validateValue(json:String){
        require(json.length in 1..MAX_VALUE_BYTES&&json.toByteArray(Charsets.UTF_8).size<=MAX_VALUE_BYTES)
        // Bound nesting before invoking the platform JSON parser.
        var depth=0
        var quoted=false
        var escaped=false
        for(c in json){
            if(quoted){
                if(escaped)escaped=false
                else if(c=='\\')escaped=true
                else if(c=='"')quoted=false
            }else{
                if(c=='"')quoted=true
                else if(c=='{'||c=='['){depth++;require(depth<=16)}
                else if(c=='}'||c==']'){depth--;require(depth>=0)}
            }
        }
        require(depth==0&&!quoted&&!escaped)
        val tokener=JSONTokener(json)
        tokener.nextValue()
        require(tokener.nextClean()=='\u0000')
    }
    private fun file(ns:Namespace):File{
        require(!Files.isSymbolicLink(root.toPath()))
        val result=File(root,ns.fileName)
        require(!Files.isSymbolicLink(result.toPath()))
        return result
    }
    data class Snapshot internal constructor(val namespace:String,val generation:Long,val json:String)
    private fun revision(ns:Namespace):Long=revisions[File(root,ns.fileName).absolutePath]?:0L
    private fun bump(ns:Namespace){
        revisions[File(root,ns.fileName).absolutePath]=Math.addExact(revision(ns),1L)
    }

    private fun read(ns:Namespace):LinkedHashMap<String,String>{
        val file=file(ns)
        if(!file.exists())return linkedMapOf()
        require(file.isFile&&file.length() in 1..MAX_BYTES.toLong())
        val bytes=file.inputStream().use{input->
            val out=java.io.ByteArrayOutputStream()
            val buffer=ByteArray(4096)
            while(true){
                val n=input.read(buffer)
                if(n<0)break
                require(n<=MAX_BYTES-out.size())
                out.write(buffer,0,n)
            }
            out.toByteArray()
        }
        val json=Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        return decode(json)
    }
    private fun decode(json:String):LinkedHashMap<String,String>{
        require(json.toByteArray(Charsets.UTF_8).size in 1..MAX_BYTES)
        // Outer object contains JSON *strings*, not nested user values.
        // Reject nested containers before parsing a corrupted file.
        var quoted=false;var escaped=false
        val trimmed=json.trim()
        require(trimmed.startsWith("{")&&trimmed.endsWith("}"))
        for(c in trimmed.substring(1,trimmed.lastIndex)){
            if(quoted){
                if(escaped)escaped=false else if(c=='\\')escaped=true else if(c=='"')quoted=false
            }else if(c=='"')quoted=true else require(c !in "{}[]")
        }
        require(!quoted&&!escaped)
        val obj=JSONObject(json)
        require(obj.length()<=MAX_KEYS)
        val map=linkedMapOf<String,String>()
        for(key in obj.keys()){
            validateKey(key)
            val value=obj.opt(key) as? String?:error("Invalid storage value")
            validateValue(value)
            map[key]=value
        }
        return map
    }
    private fun encode(values:Map<String,String>):ByteArray{
        require(values.size<=MAX_KEYS)
        val obj=JSONObject()
        for((key,value) in values){validateKey(key);validateValue(value);obj.put(key,value)}
        val bytes=obj.toString().toByteArray(Charsets.UTF_8)
        require(bytes.size<=MAX_BYTES){"Extension storage quota exceeded."}
        return bytes
    }
    private fun write(ns:Namespace,values:Map<String,String>){
        val bytes=encode(values)
        val destination=file(ns)
        check(root.isDirectory||root.mkdirs())
        if(!destination.exists()){
            val existing=checkNotNull(root.listFiles()).count{it.name.endsWith(".json")}
            require(existing<MAX_NAMESPACES){"Extension storage namespace limit reached."}
        }
        val temp=File.createTempFile("pending-",".tmp",root)
        try{
            FileOutputStream(temp).use{it.write(bytes);it.fd.sync()}
            Files.move(temp.toPath(),destination.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING)
        }finally{temp.delete()}
        bump(ns)
    }

    fun snapshot(ns:Namespace):Snapshot=synchronized(lock){
        Snapshot(ns.fileName,revision(ns),encode(read(ns)).toString(Charsets.UTF_8))
    }
    fun commit(ns:Namespace,base:Snapshot,staged:String):Boolean=synchronized(lock){
        if(base.namespace!=ns.fileName||base.generation!=revision(ns)||
            base.json!=encode(read(ns)).toString(Charsets.UTF_8))return@synchronized false
        val values=decode(staged)
        val normalized=encode(values).toString(Charsets.UTF_8)
        if(normalized!=base.json)write(ns,values)
        true
    }

    fun get(ns:Namespace,key:String):String?=synchronized(lock){validateKey(key);read(ns)[key]}
    fun set(ns:Namespace,key:String,json:String)=synchronized(lock){
        validateKey(key);validateValue(json)
        val values=read(ns)
        values[key]=json
        write(ns,values)
    }
    fun remove(ns:Namespace,key:String)=synchronized(lock){
        validateKey(key)
        val values=read(ns)
        if(values.remove(key)!=null)write(ns,values)
    }
    fun keys(ns:Namespace):List<String> = synchronized(lock){read(ns).keys.sorted()}
    fun clear(ns:Namespace):Boolean=synchronized(lock){
        val deleted=Files.deleteIfExists(file(ns).toPath())
        bump(ns)
        deleted
    }
    companion object{
        const val MAX_BYTES=64*1024
        const val MAX_VALUE_BYTES=8*1024
        const val MAX_KEYS=128
        private const val MAX_NAMESPACES=16
        private val lock=Any()
        private val revisions=HashMap<String,Long>()
    }
}
