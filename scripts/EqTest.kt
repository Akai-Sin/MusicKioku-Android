package io.github.akaisin.musickioku

import kotlin.math.abs
import kotlin.math.sqrt
fun main(){
    val flat=EqualizerCurves.presets.getValue("Flat")
    val bass=EqualizerCurves.presets.getValue("Bass boost")
    check(EqualizerCurves.frequencies.size==10)
    check(EqualizerCurves.presets.size==10 && EqualizerCurves.presets.values.all{it.size==10})
    check(EqualizerCurves.normalize(listOf(Float.NaN,99f,-99f))==listOf(0f,12f,-12f)+List(7){0f})
    check(EqualizerCurves.decode("bad,4,NaN")[1]==4f)
    check(EqualizerCurves.presetName(bass)=="Bass boost")
    check(EqualizerCurves.presetName(flat.mapIndexed{i,v->if(i==2)1f else v})=="Custom")
    check(EqualizerCurves.gainAt(bass,31.25)==6f)
    check(abs(EqualizerCurves.gainAt(bass,sqrt(31.25*62.5))-5.5f)<0.001f)
    check(EqualizerCurves.gainAt(bass,Double.NaN)==0f)
    check(EqualizerCurves.deviceLevels(flat,listOf(60.0,1000.0),-1500,1500)==listOf(0,0))
    check(EqualizerCurves.deviceLevels(bass,listOf(31.25,1000.0),-1500,1500)==listOf(0,-600))
    check(EqualizerCurves.deviceLevels(bass,listOf(1000.0),-300,300)==listOf(-300))
    check(EqualizerCurves.presets.values.all{g->EqualizerCurves.deviceLevels(g,EqualizerCurves.frequencies,-1200,1200).all{it in -1200..0}})
    println("Equalizer curves: 13 checks passed")
}
