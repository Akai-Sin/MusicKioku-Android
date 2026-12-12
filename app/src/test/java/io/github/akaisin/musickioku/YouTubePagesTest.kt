package io.github.akaisin.musickioku

import org.junit.Assert.*
import org.junit.Test

class YouTubePagesTest {
    @Test fun preservesDuplicateEntriesAndNavigatesCachedPages(){
        val first=YouTubePages<String>().append(null,listOf("a","a"),"one")
        val second=first.append("one",listOf("b"),"two")
        assertEquals(listOf("a","a"),second.previous().rows)
        assertEquals(listOf("b"),second.previous().cachedNext().rows)
        assertEquals("two",second.next)
    }
    @Test fun rejectsStaleRequestsAndStopsCursorCycles(){
        val first=YouTubePages<String>().append(null,listOf("a"),"one")
        assertTrue(runCatching{first.append("wrong",emptyList(),null)}.isFailure)
        val second=first.append("one",listOf("b"),"two")
        assertTrue(runCatching{second.previous().append("two",emptyList(),null)}.isFailure)
        assertNull(second.append("two",listOf("c"),"one").next)
    }
    @Test fun limitsRequestsToOneHundredPages(){
        var pages=YouTubePages<Int>().append(null,listOf(0),"1")
        for(i in 1 until 100) pages=pages.append(i.toString(),listOf(i),(i+1).toString())
        assertFalse(pages.canNext)
        assertTrue(pages.previous().canNext)
    }
}
