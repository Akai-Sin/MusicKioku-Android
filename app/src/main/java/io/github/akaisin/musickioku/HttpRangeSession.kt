package io.github.akaisin.musickioku

import java.io.IOException
import java.net.URI
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection

/** Single-use owner for a probe or a running stream. Closing it from a
 * control thread rejects future resources and cancels the current one.
 * Resource cleanup never runs while the owner monitor is held.
 */
internal class RangeCancellation:AutoCloseable {
    @Volatile private var stopped=false
    private var resource:AutoCloseable?=null
    fun active()=!stopped
    fun attach(next:AutoCloseable):Boolean {
        val accepted=synchronized(this){
            if(stopped||resource!=null)false else {resource=next;true}
        }
        if(!accepted)runCatching{next.close()}
        return accepted
    }
    fun detach(expected:AutoCloseable){
        synchronized(this){if(resource===expected)resource=null}
    }
    override fun close(){
        val previous=synchronized(this){
            stopped=true
            resource.also{resource=null}
        }
        previous?.let{runCatching{it.close()}}
    }
}

/** Owns the active range session and at most one adopted next session.
 * Attach this group to the playback request's cancellation owner before
 * opening the initial HTTP stream. The caller must clear any queued native
 * decoder before discarding its owner, and only promote after native
 * generation changes. Closing the group wakes both network-backed decoders.
 * Never perform resource cleanup while holding the group monitor.
 */
internal class RangeHandoffOwners:AutoCloseable {
    val initial=RangeCancellation()
    private var current:RangeCancellation?=initial
    private var next:RangeCancellation?=null
    private var stopped=false

    /** Transfer ownership only on success; rejected candidates stay with
     * the caller. The current owner cannot also be a speculative owner.
     */
    @Synchronized fun adopt(candidate:RangeCancellation):Boolean {
        if(stopped||next!=null||candidate===current||!candidate.active())return false
        next=candidate
        return true
    }

    /** Return the retired owner so the caller can clean it up away from
     * the renderer. The newly active owner remains cancellable by close().
     * Identity matching prevents stale handoff acknowledgements.
     */
    @Synchronized fun promote(expected:RangeCancellation):RangeCancellation? {
        if(stopped||next!==expected||!expected.active())return null
        val old=current?:return null
        current=expected
        next=null
        return old
    }

    /** Detach a queued owner only after the corresponding native decoder
     * has been cleared. The returned owner must be closed by the caller.
     */
    @Synchronized fun discard(expected:RangeCancellation):RangeCancellation? {
        if(stopped||next!==expected)return null
        next=null
        return expected
    }

    override fun close(){
        val owned=synchronized(this){
            if(stopped)return
            stopped=true
            listOfNotNull(current,next).also{current=null;next=null}
        }
        // Close both even if one cleanup reports a failure.
        owned.forEach{runCatching{it.close()}}
    }
}

/** Worker-only transport for an explicitly supplied, authorized HTTPS file.
 * No provider discovery, redirects, credential injection or playback selection.
 * A strong validator is required so ranges cannot combine different revisions.
 */
internal class HttpRangeSession private constructor(
    private val url:URL,private val tag:String,val total:Long,val handle:Long
):AutoCloseable{
    private val closed=AtomicBoolean(false)
    private val connections=ConcurrentHashMap.newKeySet<HttpsURLConnection>()
    private val pool=Executors.newFixedThreadPool(4){r->Thread(r,"MusicKioku-Range").apply{isDaemon=true}}
    private fun alive()=!closed.get()&&NativeRangeTransport.alive(handle)
    fun promote()=alive()&&NativeRangeTransport.promote(handle)
    /** Snapshot only: no HTTPS call and no waiting for missing ranges. */
    fun headReady()=!closed.get()&&NativeRangeTransport.headReady(handle)
    fun isComplete()=!closed.get()&&NativeRangeTransport.isComplete(handle)

    /** Preparation worker only. The native wait is bounded and wakes on
     * cancellation; never call this from the AudioTrack render loop.
     */
    fun warmHead(waitMs:Long=2000):Boolean {
        if(waitMs !in 0L..2000L||closed.get())return false
        return NativeRangeTransport.warmHead(handle,waitMs)&&!closed.get()
    }
    private fun start(){repeat(4){pool.execute{worker()}}}
    private fun worker(){
        val claim=LongArray(4)
        try{
            while(alive()){
                when(NativeRangeTransport.claim(handle,claim)){
                    -1->return
                    0->{Thread.sleep(50);continue}
                    1->Unit
                    else->throw Fatal()
                }
                val range=HttpRangePolicy.Range(claim[1],claim[2],total)
                var retry=0
                while(alive()){
                    try{
                        val data=fetch(range)
                        if(!alive())return
                        if(!NativeRangeTransport.publish(handle,claim[0],claim[1],claim[2],claim[3],data))throw Fatal()
                        break
                    }catch(e:IOException){
                        if(!alive())return
                        if(e is Fatal||retry>=HttpRangePolicy.RETRIES)throw e
                        Thread.sleep(HttpRangePolicy.delayMs(++retry))
                    }
                }
            }
        }catch(_:InterruptedException){Thread.currentThread().interrupt()}
        catch(_:Exception){if(!closed.get())NativeRangeTransport.fail(handle)}
        catch(_:LinkageError){if(!closed.get())runCatching{NativeRangeTransport.fail(handle)}}
    }
    private fun fetch(range:HttpRangePolicy.Range):ByteArray{
        val c=connection(url,range.start,range.end,tag)
        connections.add(c)
        try{
            if(!alive())throw Fatal()
            val status=c.responseCode
            if(HttpRangePolicy.retryable(status))throw IOException("temporary range response")
            if(!HttpRangePolicy.valid(status,header(c,"Content-Range"),header(c,"Content-Encoding"),
                    length(c),header(c,"ETag"),range,tag))throw Fatal()
            return body(c,(range.end-range.start+1).toInt(),::alive)
        }finally{connections.remove(c);c.disconnect()}
    }
    override fun close(){
        if(!closed.compareAndSet(false,true))return
        try{NativeRangeTransport.close(handle)}
        finally{
            pool.shutdownNow()
            connections.forEach{runCatching{it.disconnect()}}
        }
    }
    private class Fatal:IOException("invalid range response")
    companion object{
        private fun connection(url:URL,start:Long,end:Long,tag:String?):HttpsURLConnection =
            (url.openConnection() as HttpsURLConnection).apply{
                instanceFollowRedirects=false;useCaches=false
                connectTimeout=5000;readTimeout=10000
                requestMethod="GET"
                setRequestProperty("Range","bytes=$start-$end")
                setRequestProperty("Accept-Encoding","identity")
                if(tag!=null)setRequestProperty("If-Range",tag)
            }
        private fun header(c:HttpsURLConnection,name:String):String?{
            val values=c.headerFields.entries.filter{it.key?.equals(name,true)==true}.flatMap{it.value}
            if(values.size>1)throw Fatal()
            return values.singleOrNull()
        }
        private fun length(c:HttpsURLConnection):Long{
            val value=header(c,"Content-Length")?:return -1
            return value.toLongOrNull()?.takeIf{it>=0}?:throw Fatal()
        }
        private fun body(c:HttpsURLConnection,expected:Int,alive:()->Boolean):ByteArray{
            if(expected !in 1..HttpRangePolicy.MAX_BLOCK)throw Fatal()
            val data=ByteArray(expected)
            val deadline=System.nanoTime()+15_000_000_000L
            c.inputStream.use{input->
                var at=0
                while(at<expected){
                    if(!alive()||System.nanoTime()>=deadline)throw IOException("range deadline")
                    val n=input.read(data,at,expected-at)
                    if(n<=0)throw IOException("short range")
                    at+=n
                }
                if(!alive()||System.nanoTime()>=deadline)throw IOException("range deadline")
                if(input.read()!=-1)throw Fatal()
            }
            return data
        }
        /** Open one speculative source on a preparation worker. The caller
         * retains its single-use cancellation owner from before the probe
         * until consumption or discard. A full preload is optional and
         * still limited by the Rust 256 MiB per-stream budget; larger sources
         * retain only the configured head until a decoder attaches.
         *
         * A returned session is NOT necessarily ready: poll headReady()
         * without blocking, or warmHead() on the preparation worker.
         * Closing the owner wakes pending native reads and rejects late
         * resources. Do not close it after handing the same session to a
         * decoder; transfer ownership together with the session.
         */
        fun openPreload(uri:URI,cancellation:RangeCancellation,full:Boolean):HttpRangeSession?{
            val session=open(uri,headOnly=true,cancellation=cancellation)?:return null
            return try{
                if(full)session.promote()
                if(!cancellation.active()||!session.alive()){
                    cancellation.close();null
                }else session
            }catch(_:Exception){
                cancellation.close();null
            }catch(_:LinkageError){
                cancellation.close();null
            }
        }
        /** Blocking probe; invoke only on a worker. Null means use existing backend.
         * Keep cancellation on the control side until the worker exits. Closing it
         * wakes native readers and attempts to disconnect pending HTTPS I/O.
         * Platform DNS/connect cancellation is not guaranteed to be immediate.
         */
        fun open(uri:URI,headOnly:Boolean=true,cancellation:RangeCancellation=RangeCancellation()):HttpRangeSession?{
            if(!cancellation.active()||!NativeCore.available||uri.scheme!="https"||uri.host==null||uri.userInfo!=null||uri.fragment!=null)return null
            var session:HttpRangeSession?=null
            var handle=-1L
            try{
                val url=uri.toURL()
                val c=connection(url,0,0,null)
                val probe=AutoCloseable{c.disconnect()}
                if(!cancellation.attach(probe))return null
                val info=try{
                    if(!cancellation.active())return null
                    val status=c.responseCode
                    val r=HttpRangePolicy.parse(header(c,"Content-Range"))?:return null
                    val tag=HttpRangePolicy.strongTag(header(c,"ETag"))?:return null
                    if(r.start!=0L||r.end!=0L||!HttpRangePolicy.valid(status,header(c,"Content-Range"),
                            header(c,"Content-Encoding"),length(c),tag,r,tag))return null
                    body(c,1,cancellation::active)
                    r.total to tag
                }finally{
                    try{c.disconnect()}finally{cancellation.detach(probe)}
                }
                if(!cancellation.active())return null
                handle=NativeRangeTransport.create(info.first,headOnly)
                if(handle<=0)return null
                session=HttpRangeSession(url,info.second,info.first,handle)
                if(!cancellation.attach(session))return null
                session.start()
                if(!cancellation.active()){session.close();return null}
                return session
            }catch(_:Exception){
                if(session!=null){cancellation.detach(session);runCatching{session.close()}}
                else if(handle>0)runCatching{NativeRangeTransport.close(handle)}
                return null
            }catch(_:LinkageError){
                if(session!=null){cancellation.detach(session);runCatching{session.close()}}
                else if(handle>0)runCatching{NativeRangeTransport.close(handle)}
                return null
            }
        }
    }
}
