package io.github.akaisin.musickioku

fun main(){
    val toggles=mutableListOf<Boolean>()
    val heard=mutableListOf<Long>()
    var pause=false;var head=0L;var writes=0;var reads=0
    val partial=PcmOutputPump.run({reads++;8},{_,offset,_ ->
        check(offset==0);writes++;pause=true;2
    },{head},{0L},{error("raw pause must not wait")},{false},
        paused={pause},onPause={p->toggles+=p;if(p)head=1L},onPlayed={heard+=it},releaseOnPause=true)
    check(partial==PcmOutputPump.Result.PAUSED_RELEASED)
    check(reads==1&&writes==1&&heard==listOf(1L)&&toggles==listOf(false,true))
    check(PcmOutputPump.run({error("paused read")},{_,_,_->error("paused write")},
        {0L},{0L},{error("paused wait")},{false},paused={true},releaseOnPause=true)==PcmOutputPump.Result.PAUSED_RELEASED)
    var eofReads=0;var eofPause=false;var eofHead=0L
    val eof=PcmOutputPump.run({if(eofReads++==0)4 else{eofPause=true;0}},
        {_,_,n->n},{eofHead},{0L},{error("do not drain on raw pause")},{false},
        paused={eofPause},onPause={if(it)eofHead=1},releaseOnPause=true)
    check(eof==PcmOutputPump.Result.PAUSED_RELEASED&&eofReads==2)
    check(PcmOutputPump.run({error("cancelled read")},{_,_,_->error("cancelled write")},
        {0L},{0L},{error("cancelled wait")},{true},paused={true},releaseOnPause=true)==PcmOutputPump.Result.CANCELLED)
    val c=PlaybackCommands<String>()
    check(c.play("44k",44100,trackUid=11));val a=c.awaitNext(0)!!
    check(c.report(a.id,PlaybackCommands.State.PAUSED,1450,60000));check(!c.releasedPause(a.id))
    check(c.pause(false)) // a resume races with worker cleanup
    c.finish(a.id,PlaybackCommands.State.PAUSED)
    check(c.releasedPause(a.id)&&c.snapshot.positionMs==1450L&&!c.pause(false))
    check(c.play("44k",44100,c.snapshot.positionMs,trackUid=11));val b=c.awaitNext(a.id)!!
    check(b.atMs==1450L&&b.rate==44100&&!c.releasedPause(a.id))
    check(c.play("96k",96000,trackUid=12));val d=c.awaitNext(b.id)!!
    c.finish(b.id,PlaybackCommands.State.PAUSED)
    check(d.rate==96000&&d.trackUid==12L&&c.snapshot.id==d.id&&!c.releasedPause(b.id))
    c.close();check(!c.releasedPause(d.id))
    println("Raw lifecycle: partial PCM pause, final head, EOF, cancellation, rapid resume and rate-change request checks passed")
}
