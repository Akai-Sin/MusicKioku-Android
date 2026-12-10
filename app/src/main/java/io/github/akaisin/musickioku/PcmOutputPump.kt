package io.github.akaisin.musickioku

/** Transport only: the Rust mixer produces interleaved float stereo. */
internal object PcmOutputPump {
    enum class Result { COMPLETE, CANCELLED, SOURCE_ERROR, OUTPUT_ERROR, STALLED }
    fun run(read:(FloatArray)->Int,write:(FloatArray,Int,Int)->Int,head:()->Long,
            now:()->Long,wait:()->Unit,cancelled:()->Boolean,
            paused:()->Boolean={false},onPause:(Boolean)->Unit={},onPlayed:(Long)->Unit={},
            fadeFrames:Int=0,hardPause:()->Boolean={false},onHush:(Boolean)->Boolean={true}):Result {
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
        var hush=false
        var fadeLeft=0
        fun sinkPause(p:Boolean){
            if(lastPause!=p){onPause(p);lastPause=p;progress=now();updateHead()}
        }
        // Pause ramp belongs to the Rust per-source Meter. Finish any
        // partially written block, render the ramp, then drain accepted PCM.
        // Focus loss/noisy output bypasses this delay and pauses immediately.
        fun gate(writing:Boolean=false,eof:Boolean=false):Result?{
            while(!cancelled()){
                if(!paused()){
                    if(hush){
                        if(!onHush(false))return Result.SOURCE_ERROR
                        hush=false
                    }
                    fadeLeft=0;sinkPause(false);return null
                }
                if(fadeFrames>0&&!hardPause()&&lastPause==false&&!eof){
                    if(!hush){
                        if(!onHush(true))return Result.SOURCE_ERROR
                        hush=true;fadeLeft=fadeFrames;progress=now()
                    }
                    if(writing||fadeLeft>0)return null
                    updateHead()
                    if(played<written){
                        if(now()-progress>=3000)return Result.STALLED
                        wait();continue
                    }
                }
                sinkPause(true)
                wait()
            }
            return Result.CANCELLED
        }
        while(!cancelled()){
            gate()?.let{return it}
            val count=read(pcm)
            if(count<0||count>pcm.size||count%2!=0)return Result.SOURCE_ERROR
            if(count==0)break
            if(hush)fadeLeft=(fadeLeft-count/2).coerceAtLeast(0)
            var offset=0
            progress=now()
            while(offset<count){
                gate(writing=true)?.let{return it}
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
            gate(eof=true)?.let{return it}
            updateHead()
            if(played>=written)break
            if(now()-progress>=3000)return Result.STALLED
            wait()
        }
        return Result.COMPLETE
    }
}
