package io.github.akaisin.musickioku

/** Cursor history for explicit, bounded paging. Duplicate rows are intentional. */
internal data class YouTubePages<T>(
    val pages:List<List<T>> = emptyList(),
    val cursors:List<String> = emptyList(),
    val next:String? = null,
    val index:Int = 0,
) {
    val loaded:Boolean get()=pages.isNotEmpty()
    val rows:List<T> get()=pages.getOrNull(index).orEmpty()
    val canPrevious:Boolean get()=index>0
    val canNext:Boolean get()=index+1<pages.size || (next!=null && pages.size<100)

    fun previous():YouTubePages<T> = if(canPrevious) copy(index=index-1) else this
    fun cachedNext():YouTubePages<T> = if(index+1<pages.size) copy(index=index+1) else this

    fun append(requestCursor:String?, rows:List<T>, nextCursor:String?):YouTubePages<T> {
        require(pages.size<100)
        require(if(loaded) index==pages.lastIndex && requestCursor!=null && requestCursor==next else requestCursor==null)
        val used=if(requestCursor==null)cursors else cursors+requestCursor
        val safeNext=nextCursor?.takeUnless{it==requestCursor || it in used}
        return YouTubePages(pages+listOf(rows),used,safeNext,pages.size)
    }
}
