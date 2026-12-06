import com.oblivian.beat.analysis.Analyzer
import com.oblivian.beat.analysis.Note
import com.oblivian.beat.analysis.Target
import kotlin.math.*
import kotlin.random.Random

// Desktop check: builds a synthetic stereo "band" and measures how well each mode finds its target.
const val SR = 44100

data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

class Mix(val pcm: ShortArray, val kick: List<Double>, val snare: List<Double>, val hat: List<Double>,
          val voice: List<Double>, val guitar: List<Double>)

fun midiHz(m: Int) = 440.0 * 2.0.pow((m - 69) / 12.0)

fun makeMix(bpm: Double, seconds: Int, seed: Int, useDrums: Boolean = true, useVoice: Boolean = true, useGuitar: Boolean = true,
            voiceAmp: Double = 0.09, guitarAmp: Double = 0.32): Mix {
    val rnd = Random(seed)
    val n = SR * seconds
    val l = DoubleArray(n); val r = DoubleArray(n)
    val beat = 60.0 / bpm
    val kick = ArrayList<Double>(); val snare = ArrayList<Double>(); val hat = ArrayList<Double>()
    val voice = ArrayList<Double>(); val guitar = ArrayList<Double>()
    fun add(start: Double, len: Double, gl: Double, gr: Double, f: (Double) -> Double) {
        val i0 = (start * SR).toInt(); val cnt = (len * SR).toInt()
        for (i in 0 until cnt) {
            if (i0 + i >= n) break
            val tau = i.toDouble() / SR
            val fade = if (i > cnt - 400) (cnt - i) / 400.0 else 1.0
            val v = f(tau) * fade
            l[i0 + i] += v * gl; r[i0 + i] += v * gr
        }
    }
    var b = 0
    while (b * beat < seconds - 0.6) {
        val t = b * beat
        if (useDrums) add(t, 0.3, 1.0, 1.0) { tau -> 0.8 * sin(2 * PI * (55 * tau + 90 * (1 - exp(-35 * tau)) / 35)) * exp(-9 * tau) }
        kick.add(t)
        if (b % 2 == 1) {
            var lp = 0.0
            if (useDrums) add(t, 0.2, 1.0, 1.0) { tau -> lp += 0.45 * ((rnd.nextDouble() * 2 - 1) - lp); (0.9 * lp + 0.25 * sin(2 * PI * 190 * tau) + 0.15 * sin(2 * PI * 330 * tau)) * exp(-22 * tau) }
            snare.add(t)
        }
        for (h in 0..1) {
            val ht = t + h * beat / 2
            var prev = 0.0
            if (useDrums) add(ht, 0.06, 1.0, 1.0) { tau ->
                val x = rnd.nextDouble() * 2 - 1; val d = x - prev; prev = x
                0.12 * d * exp(-80 * tau)
            }
            hat.add(ht)
        }
        // voice (center): syllable every beat except every third, a quarter beat after the beat
        if (useVoice && b % 3 != 2) {
            val vt = t + 0.25 * beat
            val midi = intArrayOf(60, 62, 64, 60, 67, 65, 64, 62)[b % 8]
            val f0 = midiHz(midi)
            add(vt, 0.38, 1.0, 1.0) { tau ->
                val vib = 1 + 0.0035 * sin(2 * PI * 5.5 * tau) * min(1.0, tau / 0.1)
                var s = 0.0
                for (h in 1..12) {
                    val fh = f0 * h
                    val formant = 1.0 + 2.0 * exp(-((fh - 800) / 300).pow(2)) + 1.5 * exp(-((fh - 2500) / 500).pow(2))
                    s += formant / h * sin(2 * PI * fh * vib * tau)
                }
                val env = min(1.0, tau / 0.015) * (0.7 + 0.3 * exp(-6 * tau))
                voiceAmp * s * env
            }
            voice.add(vt)
        }
        // guitar (panned left): a plucked note three quarters into every beat
        if (useGuitar) {
            val gt = t + 0.75 * beat
            val midi = intArrayOf(52, 55, 59, 57, 52, 55, 60, 57)[b % 8]
            val f0 = midiHz(midi)
            add(gt, 0.5, 0.9, 0.18) { tau ->
                var s = 0.0
                for (h in 1..10) s += sin(2 * PI * f0 * h * tau) / h.toDouble().pow(1.2)
                guitarAmp * s * min(1.0, tau / 0.003) * exp(-4 * tau)
            }
            guitar.add(gt)
        }
        b++
    }
    val pcm = ShortArray(n * 2)
    for (i in 0 until n) {
        pcm[2 * i] = (l[i].coerceIn(-1.0, 1.0) * 30000).toInt().toShort()
        pcm[2 * i + 1] = (r[i].coerceIn(-1.0, 1.0) * 30000).toInt().toShort()
    }
    return Mix(pcm, kick, snare, hat, voice, guitar)
}

fun matchStats(notes: List<Note>, truth: List<Double>, tol: Double = 0.06): Pair<Double, Double> {
    if (notes.isEmpty()) return Pair(0.0, 0.0)
    val tp = notes.count { n -> truth.any { abs(it - n.t) <= tol } }
    val found = truth.count { t -> notes.any { abs(it.t - t) <= tol } }
    return Pair(tp.toDouble() / notes.size, found.toDouble() / truth.size)
}

fun report(label: String, mix: Mix, target: Target, truth: List<Double>, others: List<Pair<String, List<Double>>>) {
    val a = Analyzer.analyze(mix.pcm, 2, SR, target)
    val sb = StringBuilder("%-34s %3d notes: ".format(label, a.notes.size))
    val (p, r) = matchStats(a.notes, truth); sb.append("target P%3.0f%% R%3.0f%%".format(100 * p, 100 * r))
    for ((n, t) in others) { val (p2, r2) = matchStats(a.notes, t); sb.append("  | %s P%3.0f%% R%3.0f%%".format(n, 100 * p2, 100 * r2)) }
    println(sb)
}

fun spacing(notes: List<Note>): String {
    val sorted = notes.sortedBy { it.t }
    var tooClose = 0; var laneClose = 0; var chords = 0; var overChord = 0; var holdOverlap = 0
    var i = 0
    while (i < sorted.size) {
        var j = i
        while (j + 1 < sorted.size && sorted[j + 1].t - sorted[i].t < 0.001f) j++
        if (j > i) chords++
        if (j - i + 1 > 2) overChord++
        if (j + 1 < sorted.size && sorted[j + 1].t - sorted[i].t < 0.099f) tooClose++
        i = j + 1
    }
    for (lane in 0..3) {
        val l = sorted.filter { it.lane == lane }
        for (k in 1 until l.size) {
            if (l[k].t - l[k - 1].t < 0.169f) laneClose++
            if (l[k - 1].dur > 0 && l[k - 1].t + l[k - 1].dur > l[k].t - 0.119f) holdOverlap++
        }
    }
    return "spacing: <100ms gaps $tooClose, same-lane<170ms $laneClose, 3+ chords $overChord, hold overlaps $holdOverlap, chords $chords, holds ${notes.count { it.dur > 0 }}"
}

/** A sung line with long sustained notes, to check that holds get the right length. */
fun sustainedCheck() {
    val n = SR * 20
    val l = DoubleArray(n)
    val truth = listOf(1.0 to 1.2, 4.0 to 0.9, 7.0 to 2.0, 11.0 to 0.2, 13.0 to 1.5) // start, length
    for ((i, tl) in truth.withIndex()) {
        val f0 = midiHz(60 + i * 2)
        val i0 = (tl.first * SR).toInt(); val cnt = (tl.second * SR).toInt()
        for (k in 0 until cnt) {
            val tau = k.toDouble() / SR
            var v = 0.0
            for (h in 1..8) v += sin(2 * PI * f0 * h * tau) / h
            val env = min(1.0, tau / 0.02) * min(1.0, (tl.second - tau) / 0.05)
            l[i0 + k] += 0.3 * v * env
        }
    }
    val pcm = ShortArray(n * 2) { (l[it / 2] * 30000).toInt().toShort() }
    val a = Analyzer.analyze(pcm, 2, SR, Target.SINGING, isStem = true)
    println("--- held notes ---")
    for (note in a.notes) println("  note at %.2fs  hold %.2fs".format(note.t, note.dur))
    for ((start, len) in truth) {
        val n0 = a.notes.minByOrNull { abs(it.t - start) }
        val ok = n0 != null && abs(n0.t - start) < 0.06 && (if (len >= 0.6) abs(n0.dur - len) < 0.25 else n0.dur == 0f)
        println("  sung %.1fs for %.1fs -> %s".format(start, len, if (ok) "ok" else "WRONG (${n0?.dur})"))
    }
}

fun main() {
    sustainedCheck()
    println("--- stems (what the AI splitter would hand over) ---")
    val dOnly = makeMix(100.0, 24, 1, useVoice = false, useGuitar = false)
    val vOnly = makeMix(100.0, 24, 1, useDrums = false, useGuitar = false)
    val gOnly = makeMix(100.0, 24, 1, useDrums = false, useVoice = false)
    for ((label, mix, target, truth) in listOf(
        Quad("voice stem  -> Singing", vOnly, Target.SINGING, vOnly.voice),
        Quad("guitar stem -> Guitar", gOnly, Target.GUITAR, gOnly.guitar),
        Quad("drum stem   -> Drum", dOnly, Target.DRUM, (dOnly.kick + dOnly.snare + dOnly.hat).sorted())
    )) {
        val a = Analyzer.analyze(mix.pcm, 2, SR, target, isStem = true)
        val (p, r) = matchStats(a.notes, truth)
        println("%-24s %3d notes P%3.0f%% R%3.0f%%  %s".format(label, a.notes.size, 100 * p, 100 * r, spacing(a.notes)))
        if (target == Target.DRUM) {
            for ((name, list) in listOf("kick" to dOnly.kick, "snare" to dOnly.snare, "hat" to dOnly.hat)) {
                val lanes = IntArray(4)
                for (nn in a.notes) if (list.any { abs(it - nn.t) <= 0.04 }) lanes[nn.lane]++
                println("    $name -> lanes ${lanes.toList()}")
            }
        }
    }
    println("--- spacing on full mixes (no separation) ---")
    val full = makeMix(100.0, 24, 1)
    for (t in Target.values()) println("%-8s %s".format(t.label, spacing(Analyzer.analyze(full.pcm, 2, SR, t).notes)))
    println("--- isolation experiments (100 BPM) ---")
    val onlyG = makeMix(100.0, 24, 1, useDrums = false, useVoice = false)
    val onlyV = makeMix(100.0, 24, 1, useDrums = false, useGuitar = false)
    val gv = makeMix(100.0, 24, 1, useDrums = false)
    val gvLoudVoice = makeMix(100.0, 24, 1, useDrums = false, voiceAmp = 0.22, guitarAmp = 0.25)
    report("guitar-only      -> Guitar", onlyG, Target.GUITAR, onlyG.guitar, emptyList())
    report("voice-only       -> Singing", onlyV, Target.SINGING, onlyV.voice, emptyList())
    report("guitar+voice     -> Guitar", gv, Target.GUITAR, gv.guitar, listOf("voice" to gv.voice))
    report("guitar+voice     -> Singing", gv, Target.SINGING, gv.voice, listOf("guitar" to gv.guitar))
    report("loud voice mix   -> Guitar", gvLoudVoice, Target.GUITAR, gvLoudVoice.guitar, listOf("voice" to gvLoudVoice.voice))
    report("loud voice mix   -> Singing", gvLoudVoice, Target.SINGING, gvLoudVoice.voice, listOf("guitar" to gvLoudVoice.guitar))
    println("--- full mixes ---")
    for ((bpm, secs, seed) in listOf(Triple(100.0, 24, 1), Triple(128.0, 24, 2))) {
        val mix = makeMix(bpm, secs, seed)
        val drums = (mix.kick + mix.snare + mix.hat).sorted()
        println("=== $bpm BPM mix: ${mix.kick.size} kicks, ${mix.snare.size} snares, ${mix.hat.size} hats, " +
            "${mix.voice.size} voice, ${mix.guitar.size} guitar")
        for (target in Target.values()) {
            val t0 = System.nanoTime()
            val a = Analyzer.analyze(mix.pcm, 2, SR, target)
            val ms = (System.nanoTime() - t0) / 1_000_000
            val all = (drums + mix.voice + mix.guitar).sorted()
            val line = StringBuilder("%-8s bpm %6.1f notes %3d (%d ms) | ".format(target.label, a.bpm, a.notes.size, ms))
            fun s(label: String, truth: List<Double>) {
                val (p, r) = matchStats(a.notes, truth)
                line.append("%s P%3.0f%% R%3.0f%%  ".format(label, 100 * p, 100 * r))
            }
            when (target) {
                Target.RHYTHM -> s("any", all)
                Target.DRUM -> { s("drums", drums) }
                Target.SINGING -> { s("voice", mix.voice); s("(guitar)", mix.guitar); s("(drums)", drums) }
                Target.GUITAR -> { s("guitar", mix.guitar); s("(voice)", mix.voice); s("(drums)", drums) }
            }
            println(line)
            if (target == Target.DRUM) {
                for ((name, list) in listOf("kick" to mix.kick, "snare" to mix.snare, "hat" to mix.hat)) {
                    val lanes = IntArray(4)
                    for (nn in a.notes) if (list.any { abs(it - nn.t) <= 0.04 }) lanes[nn.lane]++
                    println("    $name -> lanes ${lanes.toList()}")
                }
            }
        }
    }
}
