package io.github.akaisin.musickioku

data class LyricLine(val ms: Long, val text: String)
object Lyrics {
    private val timestamp = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]")
    fun parse(source: String): List<LyricLine> {
        val offset = Regex("\\[offset:([+-]?\\d+)]", RegexOption.IGNORE_CASE)
            .find(source)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        return source.lineSequence().flatMap { line ->
            val tags = timestamp.findAll(line).toList()
            if (tags.isEmpty()) emptySequence() else {
                val body = line.substring(tags.last().range.last + 1).trim()
                tags.asSequence().mapNotNull { tag ->
                    val min = tag.groupValues[1].toLong(); val sec = tag.groupValues[2].toLong()
                    if (sec >= 60) null else {
                        val millis = tag.groupValues[3].padEnd(3, '0').toLongOrNull() ?: 0L
                        LyricLine((min * 60_000L + sec * 1000L + millis + offset).coerceAtLeast(0), body)
                    }
                }
            }
        }.sortedBy { it.ms }.toList()
    }
    fun active(lines: List<LyricLine>, position: Long): Int = lines.indexOfLast { it.ms <= position }
}
