package io.github.akaisin.musickioku
fun main(){
    val cue=CueAnalysis(2000,4000,6000,1200,true)
    check(CuePlanner.schedule(120000,60000,1f,cue)==CueSchedule(112000,6000,1200,true,true))
    check(CuePlanner.schedule(120000,60000,2f,cue)==CueSchedule(106000,6000,1200,true,false))
    check(CuePlanner.schedule(120000,114000,1f,cue)==CueSchedule(112000,4000,1200,true,true))
    check(CuePlanner.schedule(120000,117990,1f,cue)==null)
    check(CuePlanner.schedule(12000,0,1f,cue)==null)
    check(CuePlanner.schedule(13000,0,1f,cue)?.triggerMs==7000L)
    check(CuePlanner.schedule(120000,0,Float.NaN,cue)==null)
    check(CuePlanner.schedule(120000,0,1f,cue.copy(leadMs=8001))==null)
    check(CuePlanner.schedule(120000,0,1f,cue.copy(fadeMs=0))==null)
    check(CuePlanner.schedule(120000,0,.5f,cue)?.triggerMs==115000L)
    println("Cue planner: PC music end, natural outro, speed scaling, late and short tracks passed")
}
