package com.oblivian.beat.analysis

import kotlin.math.ceil

enum class Difficulty(val label: String, val notesPerSecond: Float) {
    EASY("Easy", 1.5f), NORMAL("Normal", 3f), HARD("Hard", 5f), EXPERT("Expert", 99f)
}

object DifficultyFilter {
    /** Keeps the strongest notes in every 2 second window so quiet details drop out first. */
    fun apply(notes: List<Note>, d: Difficulty): List<Note> {
        if (d.notesPerSecond >= 99f) return notes
        val window = 2f
        val keepPer = ceil(d.notesPerSecond * window).toInt()
        val kept = ArrayList<Note>()
        for ((_, group) in notes.groupBy { (it.t / window).toInt() }) {
            kept.addAll(group.sortedByDescending { it.strength }.take(keepPer))
        }
        return NoteCleanup.apply(kept)
    }
}
