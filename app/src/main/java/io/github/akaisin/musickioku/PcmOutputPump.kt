package io.github.akaisin.musickioku

/** Transport only: the Rust mixer produces interleaved float stereo. */
internal object PcmOutputPump {
    enum class Result { COMPLETE, CANCELLED, SOURCE_ERROR, OUTPUT_ERROR, STALLED }
    fun run(read:(FloatArray)->Int,write:(FloatArray,Int,Int)->Int,head:()->Long,
            now:()->Long,wait:()->Unit,cancelled:()->Boolean,
            paused:()->Boolean={false},onPause:(Boolean)->Unit={},onPlayed:(Long)->Unit={}):Result {
        val pcm=FloatArray(4096)
        val mask=0xffffffffL
        var lastHead=head() and mask
        var played=0L
        var written=0L
        var progress=now()
        fun updateHead(){
            val next=head() and mask
            val delta=(next-lastHead) and mask
            // A reset or discontinuity is not a genuine wrap.
            if(delta>0 && delta<=written-played){played+=delta;progress=now();onPlayed(played)}
            lastHead=next
        }
        var lastPause:Boolean?=null
        // Do not decode or write while paused; retain partially written PCM.
        // Reset the stall watchdog after a deliberate pause of any length.
        fun gate():Boolean{
            while(!cancelled()){
                val p=paused()
                if(lastPause!=p){
                    onPause(p);lastPause=p;progress=now();updateHead()
                }
                if(!p)return true
                wait()
            }
            return false
        }
        while(!cancelled()){
            if(!gate())return Result.CANCELLED
            val count=read(pcm)
            if(count<0||count>pcm.size||count%2!=0)return Result.SOURCE_ERROR
            if(count==0)break
            var offset=0
            progress=now()
            while(offset<count){
                if(!gate())return Result.CANCELLED
                val n=write(pcm,offset,count-offset)
                if(n<0||n>count-offset||n%2!=0)return Result.OUTPUT_ERROR
                if(n>0){offset+=n;written+=n/2;progress=now()}
                updateHead()
                if(now()-progress>=3000)return Result.STALLED
                if(n==0)wait()
            }
        }
        if(cancelled())return Result.CANCELLED
        progress=now()
        // Keep the sink running until every accepted frame has played.
        while(played<written){
            if(!gate())return Result.CANCELLED
            updateHead()
            if(played>=written)break
            if(now()-progress>=3000)return Result.STALLED
            wait()
        }
        return Result.COMPLETE
    }
}
