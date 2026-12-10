package io.github.akaisin.musickioku

/** Transport only: the Rust mixer produces interleaved float stereo. */
internal object PcmOutputPump {
    enum class Result { COMPLETE, CANCELLED, SOURCE_ERROR, OUTPUT_ERROR, DEVICE_LOST, STALLED, PAUSED_RELEASED }
    enum class Control { NONE, RESET, ERROR }
    fun run(read:(FloatArray)->Int,write:(FloatArray,Int,Int)->Int,head:()->Long,
            now:()->Long,wait:()->Unit,cancelled:()->Boolean,
            paused:()->Boolean={false},onPause:(Boolean)->Unit={},onPlayed:(Long)->Unit={},
            fadeFrames:Int=0,hardPause:()->Boolean={false},onHush:(Boolean)->Boolean={true},control:()->Control={Control.NONE},deviceLost:(Int)->Boolean={false},releaseOnPause:Boolean=false):Result {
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
        var reset=false
        fun sinkPause(p:Boolean){
            if(lastPause!=p){onPause(p);lastPause=p;progress=now();updateHead()}
        }
        // Pause ramp belongs to the Rust per-source Meter. Finish any
        // partially written block, render the ramp, then drain accepted PCM.
        // Focus loss/noisy output bypasses this delay and pauses immediately.
        fun gate(writing:Boolean=false,eof:Boolean=false):Result?{
            while(!cancelled()){
                when(control()){
                    Control.ERROR->return Result.OUTPUT_ERROR
                    Control.RESET->{
                        // Control paused/flushed the sink before returning RESET.
                        // Old queued PCM and unaccepted samples are no longer valid.
                        lastHead=head() and mask;played=0;written=0
                        progress=now();lastPause=null;hush=false;fadeLeft=0;reset=true
                        return null
                    }
                    Control.NONE->Unit
                }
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
                // Raw mode releases its sink and USB preference on pause.
                // The final played-frame callback precedes this return.
                if(releaseOnPause)return Result.PAUSED_RELEASED
                wait()
            }
            return Result.CANCELLED
        }
        render@ while(!cancelled()){
            gate()?.let{return it}
            if(reset){reset=false;continue@render}
            val count=read(pcm)
            if(count<0||count>pcm.size||count%2!=0)return Result.SOURCE_ERROR
            if(count==0){
                progress=now()
                while(played<written){
                    gate(eof=true)?.let{return it}
                    if(reset){reset=false;continue@render}
                    updateHead()
                    if(played>=written)break
                    if(now()-progress>=3000)return Result.STALLED
                    wait()
                }
                return if(cancelled())Result.CANCELLED else Result.COMPLETE
            }
            if(hush)fadeLeft=(fadeLeft-count/2).coerceAtLeast(0)
            var offset=0
            progress=now()
            while(offset<count){
                gate(writing=true)?.let{return it}
                if(reset){reset=false;continue@render}
                val n=write(pcm,offset,count-offset)
                if(n<0)return if(deviceLost(n))Result.DEVICE_LOST else Result.OUTPUT_ERROR
                if(n>count-offset||n%2!=0)return Result.OUTPUT_ERROR
                if(n>0){offset+=n;written+=n/2;progress=now()}
                updateHead()
                if(now()-progress>=3000)return Result.STALLED
                if(n==0)wait()
            }
        }
        return Result.CANCELLED
    }
}
