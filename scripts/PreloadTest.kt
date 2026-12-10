package io.github.akaisin.musickioku
import java.io.ByteArrayInputStream
fun main(){
    check(PreloadPolicy.limit(BufferProfile.RESPONSIVE,false)==8*PreloadPolicy.MIB)
    check(PreloadPolicy.limit(BufferProfile.BALANCED,false)==16*PreloadPolicy.MIB)
    check(PreloadPolicy.limit(BufferProfile.DEEP,false)==32*PreloadPolicy.MIB)
    check(PreloadPolicy.limit(BufferProfile.DEEP,true)==8*PreloadPolicy.MIB)
    check(PreloadPolicy.eligible(30000,8000,true,"a","b"))
    check(!PreloadPolicy.eligible(30000,7999,true,"a","b"))
    check(!PreloadPolicy.eligible(30000,8000,true,"a","a"))
    check(!PreloadPolicy.eligible(45001,8000,true,"a","b"))
    check(PreloadPolicy.eligible(3000,3000,true,"a","b"))
    check(!PreloadPolicy.allowedLength(-1,10) && !PreloadPolicy.allowedLength(11,10))
    val src=byteArrayOf(1,2,3)
    check(PreloadPolicy.readExact(ByteArrayInputStream(src),3){}.contentEquals(src))
    check(PreloadPolicy.readExact(ByteArrayInputStream(src),4){}==null)
    check(PreloadPolicy.readExact(ByteArrayInputStream(src),2){}==null)
    val m=PreloadMemory(10)
    val t=m.reserve("a",6)!!
    check(m.reservedBytes()==6 && m.reserve("b",1)==null)
    check(m.finish(t,ByteArray(6){1}))
    val lease=m.acquire("a")!!
    check(m.cachedBytes("a")==6)
    check(m.reserve("b",5)==null && m.cachedBytes("a")==0)
    check(m.reservedBytes()==6 && lease.bytes[0]==1.toByte())
    val b=m.reserve("b",4)!!
    check(m.reservedBytes()==10)
    m.invalidate()
    check(!m.finish(b,ByteArray(4)))
    check(m.reservedBytes()==6)
    lease.close();lease.close()
    check(m.reservedBytes()==0)
    val c=m.reserve("c",10)!!
    check(m.finish(c,ByteArray(10)))
    m.invalidate("c");check(m.cachedBytes("c")==10)
    m.invalidate("other");check(m.reservedBytes()==0)
    println("Next-track preload: bounded reads, lease budget, eligibility and invalidation checks passed")
}
