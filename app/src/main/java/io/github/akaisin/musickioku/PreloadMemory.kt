package io.github.akaisin.musickioku

import java.io.Closeable
import java.io.InputStream

object PreloadPolicy {
    const val MIB=1024*1024
    const val TOTAL_BYTES=32*MIB
    fun limit(profile:BufferProfile,lowRam:Boolean)=if(lowRam)8*MIB else when(profile){
        BufferProfile.RESPONSIVE->8*MIB
        BufferProfile.BALANCED->16*MIB
        BufferProfile.DEEP->32*MIB
    }
    fun eligible(remaining:Long,bufferedAhead:Long,isPlaying:Boolean,current:String?,next:String?):Boolean=
        isPlaying && current!=null && next!=null && current!=next &&
            remaining in 1L..45000L && bufferedAhead>=minOf(8000L,remaining)
    fun allowedLength(length:Long,limit:Int)=length in 1L..limit.toLong()
    /** Reject a changed/truncated file rather than publishing an incomplete snapshot. */
    fun readExact(input:InputStream,length:Int,check:()->Unit):ByteArray?{
        if(length<=0||length>TOTAL_BYTES)return null
        check()
        val data=ByteArray(length)
        var offset=0
        while(offset<length){
            check()
            val n=input.read(data,offset,minOf(64*1024,length-offset))
            if(n<=0)return null
            offset+=n
        }
        check()
        return if(input.read()==-1)data else null
    }
}

/** The budget includes in-flight reservations and old snapshots still leased
 * by a Media3 data source. All transitions are synchronized. */
class PreloadMemory(private val budget:Int=PreloadPolicy.TOTAL_BYTES){
    init{require(budget in 1..PreloadPolicy.TOTAL_BYTES)}
    private class Entry(val uri:String,val data:ByteArray,var refs:Int=0,var visible:Boolean=true)
    data class Ticket internal constructor(val id:Long,val uri:String,val size:Int)
    class Lease internal constructor(val bytes:ByteArray,private val release:()->Unit):Closeable{
        private var closed=false
        @Synchronized override fun close(){if(!closed){closed=true;release()}}
    }
    private val entries=mutableListOf<Entry>()
    private var slot:Entry?=null
    private var ticket:Ticket?=null
    private var serial=0L
    private var validTicket=true
    @Synchronized fun reservedBytes():Int=entries.sumOf{it.data.size}+(ticket?.size?:0)
    @Synchronized fun cachedBytes(uri:String):Int=slot?.takeIf{it.uri==uri}?.data?.size?:0
    @Synchronized fun reserve(uri:String,size:Int):Ticket?{
        if(ticket!=null || size<=0 || size>budget || uri.isBlank())return null
        if(slot?.uri==uri)return null
        invalidateSlot()
        if(reservedBytes().toLong()+size>budget)return null
        return Ticket(++serial,uri,size).also{ticket=it;validTicket=true}
    }
    @Synchronized fun finish(t:Ticket,data:ByteArray?):Boolean{
        if(ticket!=t)return false
        ticket=null
        if(!validTicket || data==null || data.size!=t.size)return false
        val e=Entry(t.uri,data)
        entries.add(e);slot=e
        return true
    }
    @Synchronized fun acquire(uri:String):Lease?{
        val e=slot?.takeIf{it.uri==uri}?:return null
        e.refs++
        return Lease(e.data){release(e)}
    }
    @Synchronized private fun release(e:Entry){
        e.refs--
        if(!e.visible&&e.refs==0)entries.remove(e)
    }
    private fun invalidateSlot(){
        slot?.let{e->e.visible=false;if(e.refs==0)entries.remove(e)}
        slot=null
    }
    @Synchronized fun invalidate(keepUri:String?=null){
        if(slot?.uri!=keepUri || keepUri==null)invalidateSlot()
        if(ticket?.uri!=keepUri || keepUri==null)validTicket=false
        // Reservation stays counted until worker exits.
    }
}
