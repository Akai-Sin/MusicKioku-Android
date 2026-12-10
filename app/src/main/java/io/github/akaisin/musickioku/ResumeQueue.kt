package io.github.akaisin.musickioku

/** Pure queue snapshot logic; duplicate entries are intentional. */
data class ResumeState(
    val ids: List<String>,
    val index: Int,
    val positionMs: Long,
    val speed: Float = 1f,
    val pitch: Float = 1f,
    val shuffle: Boolean = false,
    val repeat: Int = 0,
    val order: List<Int>? = null
)

object ResumeQueue {
    const val LIMIT = 1000

    fun validOrder(order: List<Int>, size: Int): Boolean =
        order.size == size && order.all { it in 0 until size } && order.toSet().size == size

    fun capture(ids: List<String>, index: Int, positionMs: Long,
                speed: Float, pitch: Float, shuffle: Boolean, repeat: Int,
                order: List<Int>? = null): ResumeState? {
        if (index !in ids.indices || (order != null && (!shuffle || !validOrder(order, ids.size)))) return null
        // Bound the saved window in playback order, but retain canonical order
        // for unshuffle. Slots, not media IDs, identify duplicate entries.
        val playback = order ?: ids.indices.toList()
        val selected = playback.indexOf(index)
        val start = (selected - LIMIT / 4).coerceAtLeast(0)
            .coerceAtMost((ids.size - LIMIT).coerceAtLeast(0))
        val window = playback.subList(start, minOf(start + LIMIT, ids.size))
        val canonical = window.sorted()
        val slots = canonical.withIndex().associate { it.value to it.index }
        return ResumeState(canonical.map { ids[it] }, slots.getValue(index), positionMs.coerceAtLeast(0),
            speed.takeIf { it.isFinite() }?.coerceIn(0.5f, 2f) ?: 1f,
            pitch.takeIf { it.isFinite() }?.coerceIn(0.5f, 2f) ?: 1f,
            shuffle, repeat.coerceIn(0, 2), order?.let { window.map { slots.getValue(it) } })
    }

    fun restore(state: ResumeState, available: Set<String>): ResumeState? {
        if (state.index !in state.ids.indices || state.ids.size > LIMIT ||
            (state.order != null && (!state.shuffle || !validOrder(state.order, state.ids.size)))) return null
        val surviving = state.ids.indices.filter { state.ids[it] in available }
        if (surviving.isEmpty()) return null
        val slots = surviving.withIndex().associate { it.value to it.index }
        val playback = state.order ?: state.ids.indices.toList()
        val selectedAt = playback.indexOf(state.index)
        val selected = if (state.index in slots) state.index
            else playback.drop(selectedAt + 1).firstOrNull { it in slots }
                ?: playback.take(selectedAt).last { it in slots }
        return capture(surviving.map { state.ids[it] }, slots.getValue(selected),
            if (selected == state.index) state.positionMs else 0L,
            state.speed, state.pitch, state.shuffle, state.repeat,
            state.order?.mapNotNull { slots[it] })
    }
}
