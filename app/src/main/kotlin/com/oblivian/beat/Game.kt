package com.oblivian.beat

import com.oblivian.beat.analysis.Note
import kotlin.math.abs

class Tile(val note: Note) {
    /** 0 = waiting, 1 = hit, 2 = missed */
    var state = 0
}

/** Pure game rules: judging taps against notes. Times are song seconds. */
class GameState(notes: List<Note>) {
    val tiles: List<Tile> = notes.map { Tile(it) }
    var score = 0
    var combo = 0
    var maxCombo = 0
    var perfect = 0
    var good = 0
    var miss = 0
    var lastJudge = ""
    var lastJudgeTime = -10f
    private var firstWaiting = 0

    val total get() = tiles.size
    val accuracy: Float
        get() = if (total == 0) 0f else (perfect + 0.6f * good) / total

    fun tap(lane: Int, t: Float) {
        advanceStart()
        var best: Tile? = null
        var bestDt = Float.MAX_VALUE
        var i = firstWaiting
        while (i < tiles.size && tiles[i].note.t < t + GOOD) {
            val tile = tiles[i]
            if (tile.state == 0 && tile.note.lane == lane) {
                val dt = abs(tile.note.t - t)
                if (dt <= GOOD && dt < bestDt) { best = tile; bestDt = dt }
            }
            i++
        }
        val tile = best ?: return
        tile.state = 1
        combo++
        if (combo > maxCombo) maxCombo = combo
        val bonus = 1f + minOf(combo, 50) / 50f
        if (bestDt <= PERFECT) { perfect++; score += (300 * bonus).toInt(); lastJudge = "Perfect" }
        else { good++; score += (100 * bonus).toInt(); lastJudge = "Good" }
        lastJudgeTime = t
    }

    /** Marks notes that slid past the hit window as missed. */
    fun update(t: Float) {
        var i = firstWaiting
        while (i < tiles.size && tiles[i].note.t < t - GOOD) {
            if (tiles[i].state == 0) {
                tiles[i].state = 2
                miss++
                combo = 0
                lastJudge = "Miss"
                lastJudgeTime = t
            }
            i++
        }
        advanceStart()
    }

    private fun advanceStart() {
        while (firstWaiting < tiles.size && tiles[firstWaiting].state != 0) firstWaiting++
    }

    companion object {
        const val PERFECT = 0.05f
        const val GOOD = 0.11f
    }
}
