package com.oblivian.beat

import com.oblivian.beat.analysis.Note
import kotlin.math.abs

class Tile(val note: Note) {
    /** 0 = waiting, 1 = done (hit or held to the end), 2 = missed, 3 = being held, 4 = hold dropped */
    var state = 0
    val end: Float get() = note.t + note.dur
    val isHold: Boolean get() = note.dur > 0f
}

/** Pure game rules: judging taps and holds against notes. Times are song seconds. */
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
    private val holding = ArrayList<Tile>()
    private var lastUpdate = 0f

    val total get() = tiles.size
    val accuracy: Float
        get() = if (total == 0) 0f else (perfect + 0.6f * good) / total

    /** Judges a tap. Returns the tile that was hit, or null if nothing was in range. */
    fun tap(lane: Int, t: Float): Tile? {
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
        val tile = best ?: return null
        combo++
        if (combo > maxCombo) maxCombo = combo
        val bonus = 1f + minOf(combo, 50) / 50f
        if (bestDt <= PERFECT) { perfect++; score += (300 * bonus).toInt(); lastJudge = "Perfect" }
        else { good++; score += (100 * bonus).toInt(); lastJudge = "Good" }
        lastJudgeTime = t
        if (tile.isHold) { tile.state = 3; holding.add(tile) } else tile.state = 1
        return tile
    }

    /** The finger holding [tile] lifted. Letting go near the end counts as holding it fully. */
    fun release(tile: Tile, t: Float) {
        if (tile.state != 3) return
        holding.remove(tile)
        if (t >= tile.end - HOLD_FORGIVENESS) completeHold(tile, t)
        else {
            tile.state = 4
            combo = 0
            lastJudge = "Dropped"
            lastJudgeTime = t
        }
    }

    /** Marks notes that slid past the hit window as missed and finishes holds that reached their end. */
    fun update(t: Float) {
        val dt = (t - lastUpdate).coerceIn(0f, 0.25f)
        lastUpdate = t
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
        if (holding.isNotEmpty()) {
            val it = holding.iterator()
            while (it.hasNext()) {
                val tile = it.next()
                if (t >= tile.end) { it.remove(); completeHold(tile, t) }
                else score += (HOLD_POINTS_PER_SEC * dt).toInt()
            }
        }
        advanceStart()
    }

    private fun completeHold(tile: Tile, t: Float) {
        tile.state = 1
        score += 150
        lastJudge = "Held"
        lastJudgeTime = t
    }

    private fun advanceStart() {
        while (firstWaiting < tiles.size && tiles[firstWaiting].state != 0) firstWaiting++
    }

    companion object {
        const val PERFECT = 0.05f
        const val GOOD = 0.11f
        const val HOLD_FORGIVENESS = 0.15f
        const val HOLD_POINTS_PER_SEC = 120f
    }
}
