package io.github.akaisin.musickioku

fun main(){
    var time=0L;var accepted=0L;var head=0L;var reads=0;var writes=0
    val result=PcmOutputPump.run({ if(reads++==0)8 else 0 },{_,offset,n->
        check(offset in 0..6 && n==8-offset)
        if(writes++%2==0)0 else 2.also{accepted++}
    },{head},{time},{time+=5;head=minOf(accepted,head+1)},{false})
    check(result==PcmOutputPump.Result.COMPLETE && accepted==4L && head==4L)
    fun run(read:Int,write:Int,cancel:Boolean=false):PcmOutputPump.Result{
        var clock=0L
        return PcmOutputPump.run({read},{_,_,_->write},{0L},{clock},{clock+=100},{cancel})
    }
    check(run(-1,0)==PcmOutputPump.Result.SOURCE_ERROR)
    check(run(3,0)==PcmOutputPump.Result.SOURCE_ERROR)
    check(run(4098,0)==PcmOutputPump.Result.SOURCE_ERROR)
    check(run(4,-6)==PcmOutputPump.Result.OUTPUT_ERROR)
    check(run(4,1)==PcmOutputPump.Result.OUTPUT_ERROR)
    check(run(4,6)==PcmOutputPump.Result.OUTPUT_ERROR)
    check(run(4,0)==PcmOutputPump.Result.STALLED)
    check(run(4,0,true)==PcmOutputPump.Result.CANCELLED)
    var clock=0L;var blocks=0
    check(PcmOutputPump.run({if(blocks++==0)4 else 0},{_,_,n->n},{0L},{clock},{clock+=100},{false})==PcmOutputPump.Result.STALLED)
    clock=0;blocks=0;var wrap=0xffffffffL
    check(PcmOutputPump.run({if(blocks++==0)4 else 0},{_,_,n->n},{wrap},{clock},{clock+=5;wrap=(wrap+1) and 0xffffffffL},{false})==PcmOutputPump.Result.COMPLETE)
    // Pause in the middle of a partially accepted block for longer than the
    // stall watchdog. Resume with the same PCM offset, not a fresh read.
    var t=0L;var pause=false;var nRead=0;var nWrite=0;var written=0L;var played=0L
    val toggles=mutableListOf<Boolean>()
    val resume=PcmOutputPump.run({if(nRead++==0)8 else 0},{_,offset,n->
        check(!pause)
        if(nWrite++==0){check(offset==0);pause=true;written++;2}
        else {check(offset==2&&n==6);written+=3;6}
    },{played},{t},{
        t+=1000
        if(pause&&t>=5000)pause=false
        if(!pause)played=written
    },{false},paused={pause},onPause={toggles+=it})
    check(resume==PcmOutputPump.Result.COMPLETE&&nRead==2&&written==4L)
    check(toggles==listOf(false,true,false))
    var cancelledAt=0L
    check(PcmOutputPump.run({error("paused must not decode")},{_,_,_->error("paused must not write")},{0L},{cancelledAt},{cancelledAt+=100},{cancelledAt>=500},paused={true})==PcmOutputPump.Result.CANCELLED)
    // Soft pause: finish the old block, write two ramp blocks, drain,
    // then pause. Resume clears hush before the next read.
    var ms=0L;var frames=0L;var head2=0L;var reads2=0
    var requested=false;var muted=false;var sinkPaused=false
    val events=mutableListOf<String>()
    val soft=PcmOutputPump.run({
        if(reads2++==0)4
        else if(reads2<=3){check(muted);4}
        else {check(!muted);0}
    },{_,_,n->
        frames+=n/2;requested=true;n
    },{head2},{ms},{
        ms+=10
        if(!sinkPaused)head2=frames
        else requested=false
    },{false},paused={requested},onPause={p->
        sinkPaused=p;events+="sink:$p"
        if(p)check(head2==frames&&frames==6L)
    },fadeFrames=4,onHush={h->muted=h;events+="hush:$h";true})
    check(soft==PcmOutputPump.Result.COMPLETE)
    check(events==listOf("sink:false","hush:true","sink:true","hush:false","sink:false"))
    var hardAt=0L
    check(PcmOutputPump.run({error("must not decode")},{_,_,_->error("must not write")},{0L},{hardAt},{hardAt+=10},{hardAt>=50},
        paused={true},fadeFrames=9600,hardPause={true},onHush={error("hard pause must not ramp")})==PcmOutputPump.Result.CANCELLED)
    // Seek in a partially written block: drop its remainder and rebase
    // the device head. The new block is written at offset zero.
    var seekTime=0L;var h=0L;var accepted2=0L;var r2=0;var w2=0
    var resetWanted=false
    val seekResult=PcmOutputPump.run({when(r2++){0->8;1->4;else->0}},
        {_,offset,n->
            if(w2++==0){check(offset==0&&n==8);accepted2++;resetWanted=true;2}
            else{check(offset==0&&n==4);accepted2+=2;4}
        },{h},{seekTime},{seekTime+=5;h=accepted2},{false},
        control={
            if(resetWanted){resetWanted=false;h=0;accepted2=0;PcmOutputPump.Control.RESET}
            else PcmOutputPump.Control.NONE
        })
    check(seekResult==PcmOutputPump.Result.COMPLETE&&r2==3&&w2==2&&h==2L)
    // A paused worker must still process a seek without decoding.
    var pausedTime=0L;var didReset=false
    check(PcmOutputPump.run({error("paused read")},{_,_,_->error("paused write")},{0L},{pausedTime},
        {pausedTime+=10},{pausedTime>=50},paused={true},control={
            if(!didReset){didReset=true;PcmOutputPump.Control.RESET}else PcmOutputPump.Control.NONE
        })==PcmOutputPump.Result.CANCELLED&&didReset)
    println("Float PCM output pump: partial writes, EOF drain, wrap, cancellation, pause/resume, native hush and hard pause passed")
}
