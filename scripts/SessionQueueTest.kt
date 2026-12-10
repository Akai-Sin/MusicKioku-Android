package io.github.akaisin.musickioku

fun main(){
    val q=SessionQueue<String>()
    check(q.current==null&&!q.advance(2))
    q.set(listOf("a","a","b"),1)
    val uid=q.current!!.uid
    check(q.items.map{it.uid}.distinct().size==3)
    q.add(0,listOf("c"));check(q.index==2&&q.current!!.uid==uid)
    q.move(1,3,0);check(q.index==1&&q.current!!.uid==uid)
    q.remove(0,1);check(q.index==0&&q.current!!.uid==uid)
    q.remove(0,1);check(q.current!!.uid!=uid&&q.current!!.item=="c")
    check(q.advance(1)&&q.current!!.item=="c")
    check(q.advance(0)&&q.current!!.item=="b")
    check(!q.advance(0)&&q.advance(2)&&q.index==0)
    q.remove(0,99);check(q.index==-1&&q.current==null)
    q.add(0,listOf("z"));check(q.index==0&&q.current!!.item=="z")
    q.set(emptyList(),0);check(q.index==-1)
    println("Session queue: duplicate identity, edits, selection and repeat checks passed")
}
