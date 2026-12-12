package io.github.akaisin.musickioku

import org.junit.Assert.*
import org.junit.Test

class ProviderMixSessionTest {
    private val first=ProviderMixResult("First","Artist","https://music.youtube.com/watch?v=abcdefghijk")
    private val second=ProviderMixResult("Second","Artist","https://music.youtube.com/watch?v=12345678901")

    @Test fun refreshKeepsModeAndRejectsDuplicateRequests(){
        val pending=ProviderMixSession().choose("mood:Chill")
        assertTrue(pending.loading)
        assertEquals(pending,pending.refresh())
        assertEquals(pending,pending.choose("album"))
        val ready=pending.finish(pending.request!!,listOf(first,first))
        assertEquals(listOf(first),ready.results)
        val refresh=ready.refresh()
        assertEquals("mood:Chill",refresh.request!!.mode)
        assertNotEquals(ready.request,refresh.request)
        assertEquals(listOf(first),refresh.results)
        assertEquals(refresh,refresh.finish(pending.request!!,listOf(second)))
        assertEquals(listOf(second),refresh.finish(refresh.request!!,listOf(second)).results)
    }

    @Test fun failurePreservesPreviousResultsAndAllowsRetry(){
        val initial=ProviderMixSession().choose("similar")
        val ready=initial.finish(initial.request!!,listOf(first))
        val refresh=ready.refresh()
        val failed=refresh.finish(refresh.request!!,null,"Unavailable")
        assertFalse(failed.loading)
        assertEquals(listOf(first),failed.results)
        assertEquals("Unavailable",failed.error)
        val retry=failed.refresh()
        assertNull(retry.error)
        assertEquals(emptyList<ProviderMixResult>(),retry.finish(retry.request!!,emptyList()).results)
    }

    @Test fun optionsDiscardsResultsAndOldGenerationCannotApply(){
        val pending=ProviderMixSession().choose("artist")
        val failed=pending.finish(pending.request!!,null)
        assertNull(failed.results)
        assertNotNull(failed.error)
        val options=failed.options()
        assertNull(options.request)
        val fresh=options.choose("artist")
        assertNotEquals(pending.request,fresh.request)
        assertEquals(fresh,fresh.finish(pending.request!!,listOf(first)))
    }
}
