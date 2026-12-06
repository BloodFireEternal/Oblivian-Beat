import com.oblivian.beat.GameState
import com.oblivian.beat.analysis.Note

fun check(cond: Boolean, msg: String) { if (!cond) { println("FAIL: $msg"); System.exit(1) } }

fun main() {
    val g = GameState(listOf(Note(1f, 0, 1f), Note(1f, 3, 1f), Note(2f, 1, 1f), Note(3f, 2, 1f), Note(4f, 0, 1f)))
    g.tap(0, 1.02f); g.tap(3, 0.97f)            // chord, both perfect
    check(g.perfect == 2 && g.combo == 2, "chord taps should both be perfect")
    check(g.tap(2, 2.0f) == null, "wrong lane is ignored")
    g.update(2.2f)                               // note at 2.0 slides past -> miss
    check(g.miss == 1 && g.combo == 0, "missed note should reset combo")
    g.tap(2, 3.09f)                              // good window
    check(g.good == 1, "late tap inside window is good")
    check(g.tap(0, 3.6f) == null, "tap outside window must be ignored")
    g.update(10f)
    check(g.miss == 2, "remaining note missed")
    println("taps OK: score=${g.score} perfect=${g.perfect} good=${g.good} miss=${g.miss}")

    // Held notes
    val h = GameState(listOf(Note(1f, 1, 1f, 1.5f), Note(4f, 2, 1f, 1.0f), Note(7f, 3, 1f, 1.0f)))
    h.update(0.9f)
    val a = h.tap(1, 1.01f)!!
    check(a.state == 3 && a.isHold, "hold head starts a hold")
    h.update(1.5f); h.update(2.0f)
    val pts = h.score
    check(pts > 300, "holding scores over time")
    h.release(a, 2.45f)                          // released within forgiveness of the end at 2.5
    check(a.state == 1 && h.lastJudge == "Held", "release near the end completes the hold")
    val b = h.tap(2, 4.0f)!!
    h.update(4.3f)
    h.release(b, 4.4f)                           // let go far too early
    check(b.state == 4 && h.combo == 0 && h.lastJudge == "Dropped", "early release drops the hold")
    val c = h.tap(3, 7.0f)!!
    h.update(7.5f); h.update(8.2f)               // never released: finishes by itself
    check(c.state == 1 && h.lastJudge == "Held", "holding to the end completes it")
    check(h.miss == 0, "no misses while holding")
    println("holds OK: score=${h.score}")
}
