package com.oblivian.beat.analysis

import kotlin.math.max

/**
 * Makes a chart humanly playable. Notes that no one could hit separately are merged or dropped:
 *  - notes within a few milliseconds become one chord of at most two notes,
 *  - successive taps are at least [MIN_EVENT_GAP] apart,
 *  - the same lane needs [MIN_SAME_LANE_GAP] between notes,
 *  - a held note ends before the next note in its lane.
 */
object NoteCleanup {
    const val CHORD_WINDOW = 0.045f
    const val MIN_EVENT_GAP = 0.10f
    const val MIN_SAME_LANE_GAP = 0.17f
    const val RELEASE_GAP = 0.12f
    const val MAX_CHORD = 2

    fun apply(input: List<Note>): List<Note> {
        if (input.isEmpty()) return input
        val sorted = input.sortedBy { it.t }

        // 1. Group near-simultaneous notes into events.
        val groups = ArrayList<MutableList<Note>>()
        for (n in sorted) {
            val last = groups.lastOrNull()
            if (last != null && n.t - last[0].t <= CHORD_WINDOW) last.add(n) else groups.add(mutableListOf(n))
        }
        // 2. One note per lane, at most MAX_CHORD notes, all at the time of the strongest.
        val events = groups.map { g ->
            val best = g.groupBy { it.lane }.map { (_, l) -> l.maxByOrNull { it.strength }!! }
                .sortedByDescending { it.strength }.take(MAX_CHORD)
            val t = best[0].t
            best.map { it.copy(t = t) }
        }
        // 3. Events closer than the minimum gap: the stronger one survives.
        val kept = ArrayList<List<Note>>()
        for (e in events) {
            var cur = e
            while (true) {
                val last = kept.lastOrNull() ?: break
                if (cur[0].t - last[0].t >= MIN_EVENT_GAP) break
                if (cur.maxOf { it.strength } > last.maxOf { it.strength }) kept.removeAt(kept.size - 1) else { cur = emptyList(); break }
            }
            if (cur.isNotEmpty()) kept.add(cur)
        }
        // 4. Same-lane spacing and hold truncation.
        val out = ArrayList<Note>()
        val lastIdx = IntArray(4) { -1 }
        for (e in kept) {
            for (n in e.sortedBy { it.lane }) {
                val pi = lastIdx[n.lane]
                if (pi >= 0) {
                    val prev = out[pi]
                    if (n.t - prev.t < MIN_SAME_LANE_GAP) continue
                    if (prev.dur > 0f && prev.t + prev.dur > n.t - RELEASE_GAP) {
                        val shorter = n.t - RELEASE_GAP - prev.t
                        out[pi] = prev.copy(dur = if (shorter >= 0.4f) shorter else 0f)
                    }
                }
                out.add(n.copy(dur = if (n.dur >= 0.4f) n.dur else 0f))
                lastIdx[n.lane] = out.size - 1
            }
        }
        return out.sortedBy { max(it.t, 0f) }
    }
}
