import com.oblivian.beat.GameState
import com.oblivian.beat.analysis.Note

fun check(cond: Boolean, msg: String) { if (!cond) { println("FAIL: $msg"); System.exit(1) } }

fun main() {
    val g = GameState(listOf(Note(1f, 0, 1f), Note(1f, 3, 1f), Note(2f, 1, 1f), Note(3f, 2, 1f), Note(4f, 0, 1f)))
    g.tap(0, 1.02f); g.tap(3, 0.97f)            // chord, both perfect
    check(g.perfect == 2 && g.combo == 2, "chord taps should both be perfect")
    g.tap(2, 2.0f)                               // wrong lane: ignored
    check(g.perfect == 2 && g.good == 0, "wrong lane must not score")
    g.update(2.2f)                               // note at 2.0 slides past -> miss
    check(g.miss == 1 && g.combo == 0, "missed note should reset combo")
    g.tap(2, 3.09f)                              // good window
    check(g.good == 1, "late tap inside window is good")
    g.tap(0, 3.9f - 0.3f)                        // far too early for the note at 4.0
    check(g.good == 1 && g.perfect == 2, "tap outside window must be ignored")
    g.update(10f)
    check(g.miss == 2, "remaining note missed")
    println("GameState OK: score=${g.score} perfect=${g.perfect} good=${g.good} miss=${g.miss}")
}
