package io.github.akaisin.musickioku

/** MediaSession transport queue. Duplicate media IDs must keep separate identities. */
internal class SessionQueue<T> {
    data class Entry<T>(val uid:Long,val item:T)
    private var nextUid=0L
    private val entries=mutableListOf<Entry<T>>()
    var index=-1;private set
    val items:List<Entry<T>> get()=entries.toList()
    val current:Entry<T>? get()=entries.getOrNull(index)
    fun set(items:List<T>,start:Int){
        entries.clear();entries.addAll(items.map{Entry(++nextUid,it)})
        index=if(entries.isEmpty())-1 else start.coerceIn(0,entries.lastIndex)
    }
    fun select(i:Int):Boolean{
        if(i !in entries.indices)return false
        index=i;return true
    }
    fun add(at:Int,items:List<T>){
        val uid=current?.uid
        entries.addAll(at.coerceIn(0,entries.size),items.map{Entry(++nextUid,it)})
        restore(uid,0)
    }
    fun remove(from:Int,to:Int){
        val uid=current?.uid
        val a=from.coerceIn(0,entries.size);val b=to.coerceIn(a,entries.size)
        entries.subList(a,b).clear();restore(uid,a)
    }
    fun move(from:Int,to:Int,newIndex:Int){
        val uid=current?.uid
        val a=from.coerceIn(0,entries.size);val b=to.coerceIn(a,entries.size)
        val moved=entries.subList(a,b).toList();entries.subList(a,b).clear()
        entries.addAll(newIndex.coerceIn(0,entries.size),moved);restore(uid,0)
    }
    private fun restore(uid:Long?,fallback:Int){
        val found=entries.indexOfFirst{it.uid==uid}
        index=if(found>=0)found else if(entries.isEmpty())-1 else fallback.coerceIn(0,entries.lastIndex)
    }
    /** Android Player repeat constants: OFF=0, ONE=1, ALL=2. */
    fun peekNext(repeat:Int):Entry<T>?{
        if(current==null)return null
        if(repeat==1)return current
        if(index<entries.lastIndex)return entries[index+1]
        if(repeat==2)return entries.first()
        return null
    }
    fun advance(repeat:Int):Boolean{
        val next=peekNext(repeat)?:return false
        return select(entries.indexOfFirst{it.uid==next.uid})
    }
}
