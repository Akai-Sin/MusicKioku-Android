package io.github.akaisin.musickioku

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.util.Locale
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/** Platform intake only: validate and inspect a desktop-style package.
 * Never extract to disk, install, execute JavaScript or grant permissions.
 */
internal object ExtensionPackage {
    private const val MAX_ARCHIVE=8*1024*1024
    private const val MAX_EXPANDED=16*1024*1024
    private const val MAX_ENTRY=4*1024*1024
    private const val MAX_MANIFEST=128*1024
    private const val MAX_ENTRIES=256
    private val segment=Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}")
    private val idPattern=Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}")
    private val hookPattern=Regex("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}")
    data class Preview(val id:String,val name:String,val version:String,val author:String,
        val description:String,val main:String,val hooks:List<String>,val settingsCount:Int,
        val fileCount:Int,val legacyHooks:Boolean)

    private fun safePath(raw:String):Boolean =
        raw.length in 1..512&&raw.split('/').all{segment.matches(it)&&it!="."&&it!=".."}

    private fun readBounded(input:InputStream,max:Int):ByteArray{
        val out=ByteArrayOutputStream()
        val buf=ByteArray(8192)
        while(true){
            val n=input.read(buf)
            if(n<0)break
            require(n<=max-out.size()){"Extension package exceeds size limit."}
            out.write(buf,0,n)
        }
        return out.toByteArray()
    }
    private fun utf8(bytes:ByteArray):String=Charsets.UTF_8.newDecoder()
        .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
        .decode(ByteBuffer.wrap(bytes)).toString()
    private fun field(obj:JSONObject,key:String,max:Int,default:String=""):String{
        if(!obj.has(key))return default
        val value=obj.getString(key)
        require(value.length<=max&&value.none{it.isISOControl()&&it!='\n'&&it!='\r'&&it!='\t'}){"Invalid manifest field."}
        return value
    }
    internal class Prepared internal constructor(val preview:Preview,val sha256:String,private val archive:ByteArray){
        internal fun snapshot():ByteArray=archive.copyOf()
    }
    internal fun digest(bytes:ByteArray):String=MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString(""){ "%02x".format(Locale.ROOT,it.toInt() and 255) }
    private data class Parsed(val preview:Preview,val script:ByteArray,val manifest:JSONObject)
    internal fun prepare(input:InputStream):Prepared{
        val archive=readBounded(input,MAX_ARCHIVE)
        return Prepared(parse(archive).preview,digest(archive),archive)
    }
    internal fun inspect(input:InputStream):Preview=prepare(input).preview
    /** Re-read the exact immutable snapshot using the same validated ZIP parser.
     * No paths are extracted and no additional files are exposed. */
    internal fun entryScript(prepared:Prepared):ByteArray{
        val bytes=prepared.snapshot()
        require(digest(bytes)==prepared.sha256){"Package digest mismatch."}
        val parsed=parse(bytes)
        require(parsed.preview==prepared.preview){"Manifest mismatch."}
        return parsed.script
    }
    /** Read setting definitions only from the same verified package bytes. */
    internal fun settings(prepared:Prepared):List<ExtensionSettings.Definition>{
        val bytes=prepared.snapshot()
        require(digest(bytes)==prepared.sha256)
        val parsed=parse(bytes)
        require(parsed.preview==prepared.preview)
        return ExtensionSettings.definitions(parsed.manifest)
    }

    private fun parse(archive:ByteArray):Parsed{
        val seen=HashSet<String>()
        val files=LinkedHashMap<String,ByteArray>()
        var total=0
        var count=0
        ZipInputStream(ByteArrayInputStream(archive)).use{zip->
            while(true){
                val entry=zip.nextEntry?:break
                require(++count<=MAX_ENTRIES){"Too many package entries."}
                val name=if(entry.isDirectory)entry.name.removeSuffix("/") else entry.name
                require(safePath(name)&&seen.add(name.lowercase(Locale.ROOT))){"Unsafe or duplicate archive path."}
                require(entry.size<=MAX_ENTRY){"Extension entry too large."}
                val limit=if(name=="manifest.json"||name.endsWith("/manifest.json"))MAX_MANIFEST else MAX_ENTRY
                val bytes=readBounded(zip,minOf(limit,MAX_EXPANDED-total))
                total+=bytes.size
                if(entry.isDirectory)require(bytes.isEmpty()){"Invalid directory entry."}
                else files[name]=bytes
                zip.closeEntry()
            }
        }
        require(files.isNotEmpty()){"Empty or invalid extension archive."}
        val manifests=files.keys.filter{it=="manifest.json"||it.endsWith("/manifest.json")}
        require(manifests.size==1){"Exactly one manifest.json is required."}
        val path=manifests.single()
        val root=path.removeSuffix("manifest.json")
        require(root.count{it=='/'}<=1){"Use an extension root or single enclosing folder."}
        require(files.keys.all{it.startsWith(root)}){"Package contains files outside its root."}
        require(files.keys.none{file->files.keys.any{other->other!=file&&other.startsWith("$file/")}}){"Conflicting archive paths."}
        val json=JSONObject(utf8(files.getValue(path)))
        val id=field(json,"id",128)
        val name=field(json,"name",200).trim()
        require(idPattern.matches(id)&&!id.contains("..")&&name.isNotBlank()){"Invalid extension identity."}
        val main=field(json,"main",512,"main.js")
        require(safePath(main)&&main.endsWith(".js")&&main!="manifest.json"){"Invalid entry script path."}
        val script=files[root+main]?:error("Missing entry script.")
        require(script.isNotEmpty()&&utf8(script).isNotBlank()){"Empty entry script."}
        val hooks=LinkedHashSet<String>()
        val provides=json.optJSONArray("provides")
        if(json.has("provides"))require(provides!=null){"Invalid provides array."}
        require((provides?.length()?:0)<=64){"Too many hooks."}
        if(provides!=null)for(i in 0 until provides.length()){
            val hook=provides.getString(i)
            require(hookPattern.matches(hook)){"Invalid hook name."}
            hooks.add(hook)
        }
        val actions=json.optJSONArray("actions")
        if(json.has("actions"))require(actions!=null){"Invalid actions array."}
        require((actions?.length()?:0)<=64){"Too many actions."}
        if(actions!=null)for(i in 0 until actions.length()){
            val hook=field(actions.getJSONObject(i),"name",128)
            require(hookPattern.matches(hook)){"Invalid action name."}
            hooks.add(hook)
        }
        val settings=json.optJSONArray("settings")
        if(json.has("settings"))require(settings!=null){"Invalid settings array."}
        require((settings?.length()?:0)<=128){"Too many settings."}
        if(settings!=null){
            val keys=HashSet<String>()
            for(i in 0 until settings.length()){
                val setting=settings.getJSONObject(i)
                val key=field(setting,"key",128)
                require(hookPattern.matches(key)&&keys.add(key)&&
                    field(setting,"type",64).isNotBlank()&&field(setting,"label",200).isNotBlank()){"Invalid setting definition."}
            }
        }
        return Parsed(Preview(id,name,field(json,"version",128),field(json,"author",200),
            field(json,"description",4000),main,hooks.toList(),settings?.length()?:0,files.size,hooks.isEmpty()),script,json)
    }
}
