package com.oblivian.beat.analysis

import kotlin.math.ceil

/** [keep] is the share of the song's own notes that stay, so calm songs are not stripped bare on Easy. */
enum class Difficulty(val label: String, val keep: Float) {
    EASY("Easy", 0.4f), NORMAL("Normal", 0.65f), HARD("Hard", 0.85f), EXPERT("Expert", 1f)
}

object DifficultyFilter {
    /** In every 2 second window keeps the strongest share of notes, so quiet details drop out first. */
    fun apply(notes: List<Note>, d: Difficulty): List<Note> {
        if (d.keep >= 1f) return notes
        val window = 2f
        val kept = ArrayList<Note>()
        for ((_, group) in notes.groupBy { (it.t / window).toInt() }) {
            val n = maxOf(1, ceil(group.size * d.keep).toInt())
            kept.addAll(group.sortedByDescending { it.strength }.take(n))
        }
        return NoteCleanup.apply(kept.sortedBy { it.t })
    }
}
