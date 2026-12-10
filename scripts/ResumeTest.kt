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
    val ids=listOf("a","b","a","c","d")
    val order=listOf(2,4,1,0,3)
    val shuffled=ResumeQueue.capture(ids,2,1234,1.2f,1f,true,2,order)!!
    check(shuffled.ids==ids && shuffled.index==2 && shuffled.order==order)
    check(ResumeQueue.restore(shuffled,ids.toSet())==shuffled)
    val filtered=ResumeQueue.restore(shuffled,setOf("a","b","c"))!!
    check(filtered.ids==listOf("a","b","a","c") && filtered.order==listOf(2,1,0,3))
    check(filtered.index==2 && filtered.positionMs==1234L)
    val removed=ResumeQueue.restore(shuffled,setOf("b","c","d"))!!
    check(removed.ids==listOf("b","c","d") && removed.order==listOf(2,0,1))
    check(removed.index==2 && removed.positionMs==0L)
    check(ResumeQueue.restore(shuffled.copy(index=3),setOf("a","b"))?.index==0)
    check(ResumeQueue.capture(ids,2,0,1f,1f,true,0,listOf(0,0,1,2,3))==null)
    check(ResumeQueue.restore(shuffled.copy(order=listOf(2,4,1,0,99)),ids.toSet())==null)
    check(ResumeQueue.restore(shuffled.copy(shuffle=false),ids.toSet())==null)
    val reverse=many.indices.reversed().toList()
    val large=ResumeQueue.capture(many,1500,42,1f,1f,true,0,reverse)!!
    check(large.ids.size==1000 && large.ids[large.index]=="1500")
    check(large.order!!.map { large.ids[it] }==reverse.subList(1249,2249).map { many[it] })
    check(ResumeQueue.restore(large,many.toSet())==large)
    check(ResumeQueue.restore(safe,setOf("a"))?.order==null)
    println("Playback resumption: 27 checks passed (including persistent shuffle)")
}
