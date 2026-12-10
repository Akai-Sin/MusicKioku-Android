package io.github.akaisin.musickioku

/** Strict single-range responses for an authorized, stable HTTPS resource. */
internal object HttpRangePolicy {
    const val MAX_TOTAL=2L*1024*1024*1024
    const val MAX_BLOCK=256*1024
    const val RETRIES=6
    data class Range(val start:Long,val end:Long,val total:Long)
    private val syntax=Regex("bytes ([0-9]{1,19})-([0-9]{1,19})/([0-9]{1,19})")
    fun parse(value:String?):Range? {
        val m=syntax.matchEntire(value?:return null)?:return null
        val start=m.groupValues[1].toLongOrNull()?:return null
        val end=m.groupValues[2].toLongOrNull()?:return null
        val total=m.groupValues[3].toLongOrNull()?:return null
        return Range(start,end,total).takeIf{total in 1..MAX_TOTAL&&start>=0&&end>=start&&end<total&&end-start<MAX_BLOCK}
    }
    fun strongTag(tag:String?):String?=tag?.takeIf{it.length in 2..1024&&it.first()=='"'&&it.last()=='"'&&it.substring(1,it.length-1).all{c->c.code==33||c.code in 35..126}}
    fun valid(status:Int,range:String?,encoding:String?,length:Long,tag:String?,expected:Range,expectedTag:String):Boolean =
        status==206&&parse(range)==expected&&(encoding==null||encoding.equals("identity",true))&&
            (length==-1L||length==expected.end-expected.start+1)&&strongTag(tag)==expectedTag&&strongTag(expectedTag)!=null
    fun retryable(status:Int):Boolean=status==408||status==429||status in 500..599
    fun delayMs(retry:Int):Long=400L*retry.coerceIn(1,RETRIES)*retry.coerceIn(1,RETRIES)
}
