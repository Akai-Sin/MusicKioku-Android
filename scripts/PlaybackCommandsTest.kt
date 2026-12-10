package io.github.akaisin.musickioku

fun main(){
    val c=PlaybackCommands<String>()
    check(!c.play("a",0));check(c.play("a",48000))
    val a=c.awaitNext(0)!!
    check(c.report(a.id,PlaybackCommands.State.PLAYING,100,1000))
    check(c.pause(true)&&c.isPaused(a.id));check(!c.seek(1000))
    check(c.seek(500));val b=c.awaitNext(a.id)!!
    check(b.source=="a"&&b.atMs==500L&&c.isPaused(b.id)&&c.cancelled(a.id))
    check(!c.report(a.id,PlaybackCommands.State.ENDED,1000,1000))
    c.finish(a.id,PlaybackCommands.State.ENDED);check(c.snapshot.id==b.id)
    check(c.play("b",44100));check(c.play("c",48000))
    val latest=c.awaitNext(b.id)!!;check(latest.source=="c"&&!c.isPaused(latest.id))
    check(c.report(latest.id,PlaybackCommands.State.PLAYING,300,2000))
    c.finish(latest.id,PlaybackCommands.State.ENDED);check(c.snapshot.positionMs==2000L&&c.cancelled(latest.id))
    check(c.play("d",48000));val d=c.awaitNext(latest.id)!!;c.stop()
    check(c.cancelled(d.id)&&c.snapshot.state==PlaybackCommands.State.IDLE)
    check(!c.pause(false));check(!c.seek(1));c.close()
    check(c.awaitNext(d.id)==null&&!c.play("e",48000));check(c.snapshot.state==PlaybackCommands.State.CLOSED)
    println("Playback mailbox: latest request, pause/seek, stale callbacks, stop and close passed")
}
