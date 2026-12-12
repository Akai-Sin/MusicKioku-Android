package io.github.akaisin.musickioku

internal data class ProviderMixResult(val title:String,val byline:String,val url:String)
internal data class ProviderMixRequest(val mode:String,val generation:Long)

/** One explicit metadata request at a time. Refresh the same seed/mode;
 * failed refresh leaves the last successful result intact. */
internal data class ProviderMixSession(
    val request:ProviderMixRequest?=null,
    val loading:Boolean=false,
    val results:List<ProviderMixResult>?=null,
    val error:String?=null,
    private val generation:Long=0L,
){
    fun choose(mode:String):ProviderMixSession{
        if(loading||mode.isBlank())return this
        val next=generation+1
        return ProviderMixSession(ProviderMixRequest(mode,next),true,generation=next)
    }
    fun refresh():ProviderMixSession{
        val current=request?:return this
        if(loading)return this
        val next=generation+1
        return copy(request=ProviderMixRequest(current.mode,next),loading=true,error=null,generation=next)
    }
    fun options():ProviderMixSession =
        if(loading)this else ProviderMixSession(generation=generation)
    fun finish(completed:ProviderMixRequest,rows:List<ProviderMixResult>?,failure:String?=null):ProviderMixSession{
        if(!loading||request!=completed)return this
        if(rows==null||failure!=null)return copy(loading=false,error=failure?:"This mix is unavailable.")
        return copy(loading=false,results=rows.distinctBy{it.url},error=null)
    }
}
