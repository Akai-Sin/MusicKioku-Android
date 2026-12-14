package io.github.akaisin.musickioku

import org.junit.Assert.*
import org.junit.Test

class ExtensionHttpPolicyTest{
    private fun request(url:String="https://api.example.com/v1?q=hello",
        method:String?=null,headers:Map<String,String> = emptyMap(),body:String?=null,
        timeout:Long?=null,host:String="api.example.com")=
        ExtensionHttpPolicy.validate(url,method,headers,body,timeout,host)

    @Test fun exactHostAndBoundedReadOnlyRequest(){
        val r=checkNotNull(request(headers=mapOf("Accept" to "application/json")))
        assertEquals("api.example.com",r.host)
        assertEquals("GET",r.method)
        assertEquals(1000L,r.timeoutMs)
        assertEquals(mapOf("accept" to "application/json"),r.headers)
        assertNotNull(request("https://API.EXAMPLE.COM:443/v1",method="HEAD"))
        assertNull(request(host="example.com"))
        assertNull(request(host="*.example.com"))
        assertNull(request("https://api.example.com.evil.com/"))
        assertNull(request(method="POST",body="{}"))
        assertNull(request(body=""))
        assertNull(request(timeout=2001))
        assertNull(request(timeout=0))
    }
    @Test fun rejectsAmbiguousAndForbiddenTargets(){
        for(url in listOf("http://api.example.com/","https://api.example.com:444/",
            "https://user@api.example.com/","https://api.example.com/#fragment",
            "https://api.example.com./","https://api.example.com/%0d%0a",
            "https://api.example.com/%5c","https://api.example.com/a\\b",
            "https://127.0.0.1/","https://2130706433/","https://[::1]/",
            "https://host.local/","https://xn--example.com/","https://googlevideo.com/")){
            val host=runCatching{java.net.URI(url).host}.getOrNull()?: "api.example.com"
            assertNull(url,request(url,host=host))
        }
        assertNull(request("https://api.example.com/"+"a".repeat(8192)))
    }
    @Test fun rejectsCredentialAndTransportHeaders(){
        for(name in listOf("Authorization","Cookie","Host","Proxy-Authorization",
            "Content-Length","Transfer-Encoding","Referer","Range","Connection")){
            assertNull(name,request(headers=mapOf(name to "value")))
        }
        assertNull(request(headers=mapOf("Accept" to "x\r\nInjected: y")))
        assertNull(request(headers=mapOf("Accept" to "x","accept" to "y")))
        assertNull(request(headers=mapOf("Accept" to "a".repeat(2049))))
    }
    private fun ip(vararg parts:Int)=ByteArray(parts.size){parts[it].toByte()}
    @Test fun rejectsPrivateReservedAndMixedDnsAnswers(){
        val public=ip(8,8,8,8)
        assertTrue(ExtensionHttpPolicy.validateResolved(listOf(public)))
        for(address in listOf(ip(0,1,2,3),ip(10,1,2,3),ip(100,64,0,1),
            ip(127,0,0,1),ip(169,254,169,254),ip(172,16,1,1),
            ip(192,0,0,1),ip(192,0,2,1),ip(192,168,1,1),ip(192,88,99,1),
            ip(198,18,0,1),ip(198,51,100,1),ip(203,0,113,1),ip(224,0,0,1),
            ip(255,255,255,255),ByteArray(16))){
            assertFalse(ExtensionHttpPolicy.publicIpv4(address))
            assertFalse(ExtensionHttpPolicy.validateResolved(listOf(public,address)))
        }
        assertFalse(ExtensionHttpPolicy.validateResolved(emptyList()))
        assertFalse(ExtensionHttpPolicy.validateResolved(List(17){public}))
    }
}
