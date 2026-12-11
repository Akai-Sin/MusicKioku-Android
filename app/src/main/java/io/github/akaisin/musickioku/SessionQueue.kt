package io.github.akaisin.musickioku

/** Canonical playlist plus optional permutation in playback order. */
internal data class QueueTransfer<T>(val items:List<T>,val index:Int,val order:List<Int>?=null){
    fun valid():Boolean{
        if(items.isEmpty())return index==-1&&order==null
        return index in items.indices&&(order==null||
            (order.size==items.size&&order.all{it in items.indices}&&order.toSet().size==items.size))
    }
}

/** MediaSession transport queue. Duplicate media IDs must keep separate identities. */
internal class SessionQueue<T> {
    data class Entry<T>(val uid:Long,val item:T)
    private var nextUid=0L
    private val entries=mutableListOf<Entry<T>>()
    private var original:List<Long>?=null
    val shuffled get()=original!=null
    var index=-1;private set
    val items:List<Entry<T>> get()=entries.toList()
    val current:Entry<T>? get()=entries.getOrNull(index)
    fun set(items:List<T>,start:Int){
        original=null;entries.clear();entries.addAll(items.map{Entry(++nextUid,it)})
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
    /** PC toggle: current first, shuffle all other songs, restore original order
     * around current when disabled. Use stable Android UIDs to distinguish duplicates. */
    fun setShuffle(enabled:Boolean,order:(List<T>)->IntArray?):Boolean{
        if(enabled==shuffled)return true
        if(enabled){
            if(entries.isEmpty())return false
            val cur=current?:return false
            val rotated=listOf(cur)+entries.filter{it.uid!=cur.uid}
            val permutation=order(rotated.map{it.item})?:return false
            if(permutation.size!=rotated.size||permutation.firstOrNull()!=0||
                permutation.any{it !in rotated.indices}||permutation.toSet().size!=rotated.size)return false
            original=entries.map{it.uid}
            entries.clear();entries.addAll(permutation.map{rotated[it]});index=0
        }else{
            val uid=current?.uid
            val canonical=canonicalEntries()
            entries.clear();entries.addAll(canonical)
            restore(uid,0);original=null
        }
        return true
    }
    private fun canonicalEntries():List<Entry<T>>{
        val saved=original?:return entries.toList()
        val places=saved.withIndex().associate{it.value to it.index}
        val cur=index
        val at=places[current?.uid]
        val anchor=at?:entries.take(cur.coerceAtLeast(0)).asReversed()
            .firstNotNullOfOrNull{places[it.uid]}
        val key=entries.withIndex().associate{(i,e)->
            val old=places[e.uid]
            val base=old?:anchor?:0
            val group=if(old!=null)1 else if(at!=null){if(i<cur)0 else 2}else if(anchor!=null)2 else 0
            e.uid to (base.toLong()*3+group)
        }
        return entries.sortedBy{key.getValue(it.uid)}
    }
    fun transfer():QueueTransfer<T>{
        val canonical=canonicalEntries()
        val indices=canonical.withIndex().associate{it.value.uid to it.index}
        val selected=current?.uid?.let{indices[it]}?:-1
        return QueueTransfer(canonical.map{it.item},selected,
            if(shuffled&&entries.isNotEmpty())entries.map{indices.getValue(it.uid)}else null)
    }
    /** Reject malformed snapshots before changing the queue. */
    fun adopt(snapshot:QueueTransfer<T>):Boolean{
        if(!snapshot.valid())return false
        set(snapshot.items,snapshot.index)
        val order=snapshot.order?:return true
        val uid=current?.uid
        val canonical=entries.toList()
        original=canonical.map{it.uid}
        entries.clear();entries.addAll(order.map{canonical[it]})
        restore(uid,0)
        return true
    }
    /** Android Player repeat constants: OFF=0, ONE=1, ALL=2. */
    fun peekNext(repeat:Int):Entry<T>?{
        if(current==null)return null
        if(repeat==1)return current
        if(index<entries.lastIndex)return entries[index+1]
        if(repeat==2)return entries.first()
        return null
    }
    /** A speculative next offer belongs to the heard current UID, not
     * merely a media ID or a stale playlist index after a queue edit. */
    fun peekNextFor(heardUid:Long,repeat:Int):Entry<T>?{
        if(current?.uid!=heardUid)return null
        return peekNext(repeat)
    }
    fun advance(repeat:Int):Boolean{
        val next=peekNext(repeat)?:return false
        return select(entries.indexOfFirst{it.uid==next.uid})
    }
}
