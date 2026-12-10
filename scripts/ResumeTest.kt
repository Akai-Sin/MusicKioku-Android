package io.github.akaisin.musickioku
fun main() {
    fun snap(ids: List<String>, i: Int, pos: Long = 1234L) =
        ResumeQueue.capture(ids,i,pos,1f,1f,false,0)
    val s = snap(listOf("a","b","a","c"),2)!!
    check(s.ids == listOf("a","b","a","c") && s.index == 2)
    check(ResumeQueue.restore(s,setOf("a","c"))?.let { it.index==1 && it.positionMs==1234L } == true)
    check(ResumeQueue.restore(s,setOf("b","c"))?.let { it.index==1 && it.positionMs==0L } == true)
    check(ResumeQueue.restore(s,setOf("b"))?.let { it.index==0 && it.positionMs==0L } == true)
    check(ResumeQueue.restore(s,emptySet()) == null)
    check(snap(emptyList(),0) == null)
    check(snap(listOf("a"),-1) == null)
    check(snap(listOf("a"),0,-99L)?.positionMs == 0L)
    val many = List(3000) { it.toString() }
    val window = snap(many,1500)!!
    check(window.ids.size==1000 && window.ids[window.index]=="1500")
    val tail = snap(many,2999)!!
    check(tail.ids.size==1000 && tail.ids[tail.index]=="2999")
    val safe = ResumeQueue.capture(listOf("a"),0,0,Float.NaN,Float.POSITIVE_INFINITY,true,99)!!
    check(safe.speed==1f && safe.pitch==1f && safe.repeat==2 && safe.shuffle)
    check(ResumeQueue.restore(s.copy(index=99),setOf("a"))==null)
    check(ResumeQueue.restore(s.copy(ids=many),many.toSet())==null)
    println("Playback resumption: 13 checks passed")
}
