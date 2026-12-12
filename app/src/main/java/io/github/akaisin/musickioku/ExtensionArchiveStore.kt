package io.github.akaisin.musickioku

import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/** Inert ZIP storage only, no executable files extracted. The filename
 * binds the locally accepted digest to the normalized extension identity.
 * A digest is integrity evidence, not a publisher signature.
 */
internal class ExtensionArchiveStore(private val root:File){
    data class Entry(val fileName:String,val id:String,val sha256:String,val preview:ExtensionPackage.Preview?)
    private val pattern=Regex("([a-z0-9_][a-z0-9_.-]{0,127})\\.([0-9a-f]{64})\\.zip")
    private fun identity(id:String)=id.lowercase(Locale.ROOT)
    private fun archives():List<File>{
        if(!root.exists())return emptyList()
        check(root.isDirectory){"Extension storage unavailable."}
        return checkNotNull(root.listFiles()).filter{pattern.matches(it.name)}.sortedBy{it.name}
    }
    fun list():List<Entry> = synchronized(lock){
        archives().take(MAX_PACKAGES).map{file->
            val match=checkNotNull(pattern.matchEntire(file.name))
            val (id,digest)=match.destructured
            val preview=runCatching{
                require(!Files.isSymbolicLink(file.toPath())&&file.isFile)
                val prepared=file.inputStream().use{ExtensionPackage.prepare(it)}
                require(prepared.sha256==digest&&identity(prepared.preview.id)==id)
                prepared.preview
            }.getOrNull()
            Entry(file.name,id,digest,preview)
        }
    }

    /** Load only the requested current archive, verifying its exact ID and digest.
     * Snapshot remains private to the caller and is never extracted to disk. */
    fun verifiedSnapshot(entry:Entry):ExtensionPackage.Prepared = synchronized(lock){
        val match=pattern.matchEntire(entry.fileName)?:error("Invalid package identity.")
        val (id,digest)=match.destructured
        require(id==entry.id&&digest==entry.sha256&&entry.preview!=null){"Package identity mismatch."}
        val file=File(root,entry.fileName)
        require(!Files.isSymbolicLink(file.toPath())&&file.isFile){"Package unavailable."}
        val prepared=file.inputStream().use{ExtensionPackage.prepare(it)}
        require(prepared.sha256==digest&&identity(prepared.preview.id)==id&&prepared.preview==entry.preview){
            "Package changed or failed integrity verification."
        }
        prepared
    }

    fun install(prepared:ExtensionPackage.Prepared):Entry = synchronized(lock){
        val bytes=prepared.snapshot()
        val checked=ExtensionPackage.prepare(ByteArrayInputStream(bytes))
        require(checked.sha256==prepared.sha256&&checked.preview==prepared.preview){"Package changed after preview."}
        val id=identity(checked.preview.id)
        val name="$id.${checked.sha256}.zip"
        require(pattern.matches(name))
        check(root.isDirectory||root.mkdirs()){"Extension storage unavailable."}
        val existing=archives()
        check(existing.size<MAX_PACKAGES){"Extension storage limit reached."}
        check(existing.none{pattern.matchEntire(it.name)?.groupValues?.get(1)==id}){
            "This extension ID is already stored. Remove it explicitly before installing another package."
        }
        val destination=File(root,name)
        val temp=File.createTempFile("pending-",".tmp",root)
        try{
            FileOutputStream(temp).use{output->output.write(bytes);output.fd.sync()}
            check(!destination.exists())
            Files.move(temp.toPath(),destination.toPath(),StandardCopyOption.ATOMIC_MOVE)
        }finally{temp.delete()}
        Entry(name,id,checked.sha256,checked.preview)
    }

    fun remove(fileName:String):Boolean = synchronized(lock){
        require(pattern.matches(fileName)){"Invalid package identity."}
        val file=File(root,fileName)
        Files.deleteIfExists(file.toPath())
    }

    companion object{
        private const val MAX_PACKAGES=16
        private val lock=Any()
    }
}
