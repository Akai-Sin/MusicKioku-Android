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
    q.set(listOf("a","b","a","c","d"),2)
    val original=q.items.map{it.uid}
    val current=q.current!!.uid
    check(!q.setShuffle(true){intArrayOf(0,1,1,3,4)})
    check(!q.shuffled&&q.items.map{it.uid}==original)
    check(q.setShuffle(true){intArrayOf(0,4,3,2,1)})
    check(q.shuffled&&q.index==0&&q.current!!.uid==current)
    check(q.items.map{it.uid}.toSet()==original.toSet())
    q.add(1,listOf("new"))
    check(q.setShuffle(false){error("must not shuffle on restore")})
    check(!q.shuffled&&q.current!!.uid==current)
    check(q.items.filter{it.item!="new"}.map{it.uid}==original)
    check(q.items[q.index+1].item=="new")
    check(q.setShuffle(true){IntArray(it.size){i->i}})
    q.remove(1,2)
    check(q.setShuffle(false){null})
    check(q.items.size==5&&q.current!!.uid==current)
    q.set(emptyList(),0)
    check(!q.setShuffle(true){intArrayOf()})
    println("Session queue: duplicate identity, edits, repeat, shuffle and restore checks passed")
}
