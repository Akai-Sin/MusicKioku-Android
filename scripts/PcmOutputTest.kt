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
    println("Float PCM output pump: partial writes, EOF drain, wrap, cancellation and errors passed")
}
