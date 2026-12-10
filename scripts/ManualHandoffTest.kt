package io.github.akaisin.musickioku

fun main(){
    val q=ManualMailbox<String>()
    val a=ManualMailbox.Request(1L,11L,"a",0L,ManualFade(6000))
    val b=a.copy(uid=12L,source="b")
    q.offer(a);q.offer(b);check(q.take(2)==null);check(q.take(1)==b);check(q.take(1)==null)
    q.offer(a);q.clear();check(q.take(1)==null)
    check(ManualFadePlanner.plan(0,false,10000,2000,1f)==ManualFade())
    check(ManualFadePlanner.plan(6000,false,20000,1000,1f)==ManualFade(6000))
    check(ManualFadePlanner.plan(6000,true,20000,18000,2f,1000,1000)==ManualFade(500,true,true))
    check(ManualFadePlanner.plan(6000,false,20000,19999,1f).ms==40)
    check(ManualFadePlanner.plan(6000,false,0,0,1f).ms==6000)
    check(ManualFadePlanner.plan(6000,true,10000,0,Float.NaN)==ManualFade())
    println("Manual handoff: latest target, session scope, cancel, desktop fade and speed checks passed")
}
