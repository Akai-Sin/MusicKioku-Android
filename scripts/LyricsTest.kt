package io.github.akaisin.musickioku
fun main() {
    val lines = Lyrics.parse("[offset:-100]\n[00:01.25][00:03.500]Line\n[00:02]Middle\n[00:61]invalid\n[ar:Example]")
    check(lines.map { it.ms } == listOf(1150L,1900L,3400L))
    check(lines.map { it.text } == listOf("Line","Middle","Line"))
    check(Lyrics.active(lines,0)==-1 && Lyrics.active(lines,2000)==1)
    check(Lyrics.parse("[00:00.01]a").single().ms==10L)
    println("LRC: 4 checks passed")
}
