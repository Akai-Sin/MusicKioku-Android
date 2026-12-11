package io.github.akaisin.musickioku

import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

fun main(){
    val owner=RangeCancellation()
    val closed=AtomicInteger()
    val probe=AutoCloseable{closed.incrementAndGet()}
    val session=AutoCloseable{closed.incrementAndGet()}
    check(owner.attach(probe))
    owner.detach(probe)
    probe.close()
    check(owner.attach(session))
    owner.detach(probe) // stale cleanup must not remove the session
    owner.close()
    owner.close()
    check(!owner.active()&&closed.get()==2)
    check(!owner.attach(AutoCloseable{closed.incrementAndGet()}))
    check(closed.get()==3)

    val exclusive=RangeCancellation()
    check(exclusive.attach(AutoCloseable{}))
    check(!exclusive.attach(AutoCloseable{closed.incrementAndGet()}))
    exclusive.close()
    check(closed.get()==4)

    repeat(100){
        val gate=RangeCancellation()
        val count=AtomicInteger()
        val go=CountDownLatch(1)
        val worker=thread{go.await();gate.attach(AutoCloseable{count.incrementAndGet()})}
        val stop=thread{go.await();gate.close()}
        go.countDown()
        worker.join();stop.join()
        check(!gate.active()&&count.get()==1)
    }
    val bad=RangeCancellation()
    check(bad.attach(AutoCloseable{error("cleanup failure")}))
    bad.close()
    check(!bad.active())
    println("Range cancellation ownership and 100 attach/close races passed")
}
