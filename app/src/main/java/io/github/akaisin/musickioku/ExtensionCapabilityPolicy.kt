package io.github.akaisin.musickioku

/** An approval is bound to exact reviewed bytes and one declared hook.
 * No wildcard/legacy permission, implicit enable, network or runtime authority. */
internal object ExtensionCapabilityPolicy {
    const val AUDIO_SOURCE="audio.source"
    private val id=Regex("[a-z0-9_][a-z0-9_.-]{0,127}")
    private val digest=Regex("[0-9a-f]{64}")

    fun key(entry:ExtensionArchiveStore.Entry,hook:String):String?{
        val preview=entry.preview?:return null
        if(hook!=AUDIO_SOURCE||preview.legacyHooks)return null
        if(hook !in preview.hooks&&"audio-source" !in preview.hooks)return null
        if(!id.matches(entry.id)||entry.id.contains("..")||!digest.matches(entry.sha256))return null
        if(!preview.id.equals(entry.id,ignoreCase=true))return null
        if(entry.fileName!="${entry.id}.${entry.sha256}.zip")return null
        return "capability:${entry.id}:${entry.sha256}:$hook"
    }

    fun approved(entry:ExtensionArchiveStore.Entry,hook:String,read:(String)->Boolean):Boolean=
        key(entry,hook)?.let(read)==true
}
