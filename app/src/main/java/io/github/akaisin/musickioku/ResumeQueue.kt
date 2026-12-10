package io.github.akaisin.musickioku

/** Pure queue snapshot logic; duplicate entries are intentional. */
data class ResumeState(
    val ids: List<String>,
    val index: Int,
    val positionMs: Long,
    val speed: Float = 1f,
    val pitch: Float = 1f,
    val shuffle: Boolean = false,
    val repeat: Int = 0
)

object ResumeQueue {
    const val LIMIT = 1000

    fun capture(ids: List<String>, index: Int, positionMs: Long,
                speed: Float, pitch: Float, shuffle: Boolean, repeat: Int): ResumeState? {
        if (index !in ids.indices) return null
        // Keep the current item and as many upcoming tracks as possible.
        val start = (index - LIMIT / 4).coerceAtLeast(0)
            .coerceAtMost((ids.size - LIMIT).coerceAtLeast(0))
        return ResumeState(ids.subList(start, minOf(start + LIMIT, ids.size)).toList(),
            index - start, positionMs.coerceAtLeast(0),
            speed.takeIf { it.isFinite() }?.coerceIn(0.5f, 2f) ?: 1f,
            pitch.takeIf { it.isFinite() }?.coerceIn(0.5f, 2f) ?: 1f,
            shuffle, repeat.coerceIn(0, 2))
    }

    fun restore(state: ResumeState, available: Set<String>): ResumeState? {
        if (state.index !in state.ids.indices || state.ids.size > LIMIT) return null
        val surviving = state.ids.indices.filter { state.ids[it] in available }
        if (surviving.isEmpty()) return null
        val selected = if (state.index in surviving) state.index
            else surviving.firstOrNull { it > state.index } ?: surviving.last()
        return capture(surviving.map { state.ids[it] }, surviving.indexOf(selected),
            if (selected == state.index) state.positionMs else 0L,
            state.speed, state.pitch, state.shuffle, state.repeat)
    }
}
