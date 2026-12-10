package io.github.akaisin.musickioku

fun main(){
    val g=BackendProbeGate<String>()
    val a=g.begin("paused:a")!!
    check(g.begin("paused:a")==null)
    val b=g.begin("paused:b")!!
    check(!g.accept(a,"paused:a"))
    check(g.accept(b,"paused:b"))
    check(!g.accept(b,"paused:b"))
    check(g.begin("paused:b")==null)
    g.reset()
    val c=g.begin("paused:b")!!
    check(!g.accept(c,null))
    g.reset()
    val d=g.begin("paused:b")!!
    g.reset()
    check(!g.accept(d,"paused:b"))
    val e=g.begin("paused:b")!!
    check(g.accept(e,"paused:b"))
    println("Backend probe gate: stale, duplicate, cancelled and changed-state results rejected")
}
