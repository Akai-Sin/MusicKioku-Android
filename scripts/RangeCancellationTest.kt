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
    // A request cancellation owns the current decoder and only one next
    // decoder, including after a gapless generation handoff.
    val root=RangeCancellation()
    val group=RangeHandoffOwners()
    val a=AtomicInteger()
    val b=AtomicInteger()
    val c=AtomicInteger()
    val candidate=RangeCancellation()
    val other=RangeCancellation()
    check(root.attach(group))
    check(group.initial.attach(AutoCloseable{a.incrementAndGet()}))
    check(candidate.attach(AutoCloseable{b.incrementAndGet()}))
    check(other.attach(AutoCloseable{c.incrementAndGet()}))
    check(!group.adopt(group.initial))
    check(group.adopt(candidate))
    check(!group.adopt(other))
    check(group.discard(other)==null)
    check(group.promote(other)==null)
    val retired=group.promote(candidate)
    check(retired===group.initial)
    retired!!.close()
    check(a.get()==1&&candidate.active())
    check(!group.adopt(candidate))
    check(group.adopt(other))
    root.close()
    root.close()
    check(b.get()==1&&c.get()==1)
    check(!group.adopt(RangeCancellation()))
    check(group.promote(other)==null)

    val discarded=RangeHandoffOwners()
    val pending=RangeCancellation()
    val pendingClosed=AtomicInteger()
    check(pending.attach(AutoCloseable{pendingClosed.incrementAndGet()}))
    check(discarded.adopt(pending))
    check(discarded.discard(pending)===pending)
    check(discarded.promote(pending)==null)
    pending.close()
    discarded.close()
    check(pendingClosed.get()==1)
    check(!discarded.initial.active())

    // Closing a root concurrently with candidate adoption must either
    // cancel the adopted owner or leave rejection cleanup with the caller.
    repeat(100){
        val gate=RangeHandoffOwners()
        val incoming=RangeCancellation()
        val count=AtomicInteger()
        check(incoming.attach(AutoCloseable{count.incrementAndGet()}))
        val go=CountDownLatch(1)
        val worker=thread{go.await();if(!gate.adopt(incoming))incoming.close()}
        val stop=thread{go.await();gate.close()}
        go.countDown()
        worker.join();stop.join()
        check(!incoming.active()&&count.get()==1)
    }

    // A promotion racing cancellation cannot leak the retired owner.
    repeat(100){
        val gate=RangeHandoffOwners()
        val incoming=RangeCancellation()
        val oldClosed=AtomicInteger()
        val nextClosed=AtomicInteger()
        check(gate.initial.attach(AutoCloseable{oldClosed.incrementAndGet()}))
        check(incoming.attach(AutoCloseable{nextClosed.incrementAndGet()}))
        check(gate.adopt(incoming))
        val go=CountDownLatch(1)
        val worker=thread{go.await();gate.promote(incoming)?.close()}
        val stop=thread{go.await();gate.close()}
        go.countDown()
        worker.join();stop.join()
        check(oldClosed.get()==1&&nextClosed.get()==1)
    }
    println("Range cancellation and handoff ownership passed (300 concurrent races)")
}
