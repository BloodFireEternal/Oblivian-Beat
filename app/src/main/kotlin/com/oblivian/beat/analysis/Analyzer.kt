package com.oblivian.beat.analysis

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** What the chart should follow. */
enum class Target(val label: String, val hint: String) {
    RHYTHM("Rhythm", "Beat and groove of the whole song"),
    SINGING("Singing", "Sung words and syllables (best effort)"),
    DRUM("Drum", "Kick, snare and hats on separate lanes"),
    GUITAR("Guitar", "Guitar notes, favors panned guitars (best effort)")
}

/** [dur] > 0 makes this a held note that lasts that many seconds. */
data class Note(val t: Float, val lane: Int, val strength: Float, val dur: Float = 0f)
data class Analysis(val target: Target, val bpm: Float, val durationSec: Float, val notes: List<Note>)

/**
 * Turns decoded audio into a 4-lane chart. Pure Kotlin so it can be tested on a desktop JVM.
 * No machine-learning model is used; every mode is signal processing, so Singing and Guitar are
 * approximations unless the analyzed audio is already a separated stem.
 */
object Analyzer {
    const val N = 1024
    const val H = 512

    private enum class SpecKind { MID, CENTER, PANNED }
    private class Spec(val lg: Array<FloatArray>, val centroid: FloatArray)
    private class Peak(val pos: Float, val frame: Int, val strength: Float)
    private class Raw(val t: Float, val strength: Float, val frame: Int)
    private class Grid(val bpm: Float, val snap: Boolean, val step: Float, val offset: Float)

    /** pcm is interleaved 16-bit with [channels] 1 or 2. */
    fun analyze(
        pcm: ShortArray, channels: Int, sampleRate: Int, target: Target,
        isStem: Boolean = false,
        onProgress: (Float) -> Unit = {}
    ): Analysis {
        val factor = max(1, (sampleRate / 22050.0).roundToInt())
        val sr2 = sampleRate / factor
        val n = pcm.size / channels / factor
        val stereo = channels > 1
        val duration = pcm.size.toFloat() / channels / sampleRate
        val left = FloatArray(n)
        val right = if (stereo) FloatArray(n) else left
        for (i in 0 until n) {
            var sl = 0; var sr = 0
            for (j in 0 until factor) {
                val idx = (i * factor + j) * channels
                sl += pcm[idx]
                if (stereo) sr += pcm[idx + 1]
            }
            left[i] = sl / (32768f * factor)
            if (stereo) right[i] = sr / (32768f * factor)
        }
        val nFrames = if (n < N) 0 else 1 + (n - N) / H
        if (nFrames < 32) return Analysis(target, 0f, duration, emptyList())

        val binHz = sr2.toFloat() / N
        fun bin(hz: Float) = (hz / binHz).roundToInt()
        val kmax = min(N / 2 - 1, bin(9000f))
        val fps = sr2.toFloat() / H
        fun tOf(pos: Float) = (pos * H + N / 2f) / sr2

        // On a separated stem the instrument is already isolated, so stereo tricks are not needed.
        val kind = when {
            isStem -> SpecKind.MID
            target == Target.GUITAR -> SpecKind.PANNED
            target == Target.SINGING -> SpecKind.CENTER
            else -> SpecKind.MID
        }
        val spec = spectrogram(left, right, stereo, nFrames, kmax, kind) { onProgress(it * 0.8f) }
        val lg = spec.lg

        val result: Pair<Float, List<Note>> = when (target) {
            Target.RHYTHM -> {
                val flux = fluxRows(lg, 1, min(kmax, bin(8000f)))
                val peaks = pickPeaks(flux, 1.5f, 8, 3)
                val grid = fitGrid(flux, peaks, fps)
                val raws = toRaw(peaks, grid, 0.07f, false, ::tOf)
                val cs = FloatArray(raws.size) { i ->
                    (spec.centroid[raws[i].frame] + spec.centroid[min(nFrames - 1, raws[i].frame + 1)]) / 2f
                }
                val lanes = antiRepeat(lanesByThreshold(cs))
                Pair(grid.bpm, raws.mapIndexed { i, r -> Note(r.t, lanes[i], r.strength) })
            }

            Target.DRUM -> {
                // Anything still loud after a median over time is sustained (bass, voice, guitar).
                // What rises above that median is a short transient, i.e. a drum hit.
                val med = timeMedian(lg, 1, kmax, 4)
                val edges = intArrayOf(max(1, bin(30f)), bin(150f), bin(1000f), bin(5000f), kmax)
                // Average transient size per frequency bin, for kick / low-mid / high-mid / top bands.
                val r = Array(4) { FloatArray(nFrames) }
                for (f in 0 until nFrames) {
                    for (b in 0..3) {
                        var sum = 0f
                        for (k in edges[b] until edges[b + 1]) {
                            val d = lg[f][k] - med[f][k - 1]
                            if (d > 0f) sum += d
                        }
                        r[b][f] = sum / max(1, edges[b + 1] - edges[b])
                    }
                }
                // Each band is scaled by its own average so quiet hats count as much as a loud kick.
                val norm = Array(4) { b ->
                    val m = r[b].average().toFloat() + 1e-4f
                    FloatArray(nFrames) { r[b][it] / m }
                }
                val ev = FloatArray(nFrames) { f -> norm[0][f] + norm[1][f] + norm[2][f] + norm[3][f] }
                val peaks = pickPeaks(ev, 1.8f, 8, 2, 0.1f)
                val grid = fitGrid(ev, peaks, fps)
                val raws = toRaw(peaks, grid, 0.05f, true, ::tOf)
                // Each hit gets the pitch-centre of its transient (low thump ... high sizzle). Lanes are then
                // spread over THIS song's own range, so similar-sounding hits always share a lane and all
                // four lanes get used whatever the drum kit sounds like.
                val keep = ArrayList<Raw>()
                val cent = ArrayList<Float>()
                val kick = ArrayList<Boolean>()
                for (raw in raws) {
                    var num = 0f
                    var den = 0f
                    var peak = -1f
                    for (f in max(0, raw.frame - 1)..min(nFrames - 1, raw.frame + 1)) {
                        var n2 = 0f
                        var d2 = 0f
                        for (k in edges[0] until edges[4]) {
                            val lin = (exp(lg[f][k]) - 1f) / 10f
                            val base = (exp(med[f][k - 1]) - 1f) / 10f
                            if (lin > base) { val e = lin - base; n2 += ln(k.toFloat()) * e; d2 += e }
                        }
                        if (d2 > peak) { peak = d2; num = n2; den = d2 }
                    }
                    if (den <= 0f) continue
                    // a thump with little else on top is the kick
                    var low = 0f
                    for (k in edges[0] until edges[1]) {
                        val f = raw.frame
                        val lin = (exp(lg[f][k]) - 1f) / 10f
                        val base = (exp(med[f][k - 1]) - 1f) / 10f
                        if (lin > base) low += lin - base
                    }
                    keep.add(raw); cent.add(num / den); kick.add(low / den >= 0.4f)
                }
                val rest = keep.indices.filter { !kick[it] }
                val restLanes = lanesByThreshold(FloatArray(rest.size) { cent[rest[it]] }, 3, 1)
                val dl = IntArray(keep.size)
                for ((j, i) in rest.withIndex()) dl[i] = restLanes[j]
                val notes = keep.mapIndexed { i, r -> Note(r.t, dl[i], r.strength) }
                Pair(grid.bpm, notes)
            }

            Target.SINGING, Target.GUITAR -> {
                val sing = target == Target.SINGING
                val k0 = bin(if (sing) 150f else 80f)
                val k1 = min(kmax, bin(if (sing) 3500f else 5000f))
                // A median over time keeps sustained tones and removes short transients (drums).
                // Step 1 (vocal / guitar filter) already happened in the stereo spectrogram above.
                // Step 2 (rhythm filter): split what is left into steady tones and sharp hits, and keep the tones.
                val linear = kind == SpecKind.MID
                val masked = hpss(lg, k0, k1, linear, keepHarmonic = true)
                val hv = timeMedian(masked, 0, k1 - k0, 1)
                val flux = fluxRows(hv, 0, hv[0].size)
                val floor = if (isStem) 0.15f else 0.3f
                val peaks = if (sing) pickPeaks(flux, 1.7f, 10, 5, floor) else pickPeaks(flux, 1.5f, 10, 3, floor)
                val midiLo = if (sing) 43 else 40
                val midiHi = if (sing) 79 else 88
                // Linear loudness of the band over time.
                val energy = FloatArray(nFrames) { f ->
                    var e = 0f
                    for (k in 0 until hv[f].size) e += if (kind == SpecKind.MID) (exp(hv[f][k]) - 1f) / 10f else hv[f][k]
                    e
                }
                // Follow the melody as one continuous line (like a human ear does) instead of
                // guessing from isolated loudness spikes, then cut that line into notes.
                val contour = melodyContour(hv, k0, binHz, midiLo, midiHi)
                val reattack = BooleanArray(nFrames)
                for (pk in peaks) {
                    val f = pk.frame
                    val rise = energy[min(nFrames - 1, f + 3)] / max(energy[max(0, f - 4)], 1e-6f)
                    if (rise >= 1.4f) reattack[f] = true
                }
                val segs = segmentContour(contour, reattack, nFrames)
                val maxE = energy.sorted()[(nFrames * 0.95f).toInt().coerceAtMost(nFrames - 1)] + 1e-6f
                val lanes = lanesByThreshold(FloatArray(segs.size) { segs[it].pitch })
                val minGap = if (sing) 0.12f else 0.08f
                val notes = ArrayList<Note>()
                for ((i, sg) in segs.withIndex()) {
                    val t = tOf(sg.start.toFloat())
                    if (notes.isNotEmpty() && t - notes.last().t < minGap) continue
                    val len = (sg.end - sg.start + 1) / fps
                    val dur = if (len >= MIN_HOLD_SEC) len - 0.05f else 0f
                    val strength = (energy[min(nFrames - 1, sg.start + 2)] / maxE).coerceIn(0.05f, 1f)
                    notes.add(Note(t, lanes[i], strength, dur))
                }
                Pair(0f, notes)
            }
        }
        onProgress(1f)
        return Analysis(target, result.first, duration, NoteCleanup.apply(result.second))
    }


    // ---------------------------------------------------------------- spectrogram

    private fun spectrogram(
        left: FloatArray, right: FloatArray, stereo: Boolean, nFrames: Int, kmax: Int,
        kind: SpecKind, progress: (Float) -> Unit
    ): Spec {
        val fft = Fft(N)
        val win = FloatArray(N) { (0.5 - 0.5 * kotlin.math.cos(2.0 * Math.PI * it / (N - 1))).toFloat() }
        val re = FloatArray(N)
        val im = FloatArray(N)
        val lg = Array(nFrames) { FloatArray(kmax) }
        val centroid = FloatArray(nFrames)
        val logK = FloatArray(kmax) { ln(max(1, it).toFloat()) }
        for (f in 0 until nFrames) {
            val off = f * H
            for (i in 0 until N) {
                re[i] = left[off + i] * win[i]
                im[i] = if (stereo) right[off + i] * win[i] else 0f
            }
            fft.transform(re, im)
            var num = 0f
            var den = 0f
            val row = lg[f]
            for (k in 1 until kmax) {
                val k2 = N - k
                val lre: Float; val lim: Float; val rre: Float; val rim: Float
                if (stereo) {
                    // Two real signals in one complex FFT: split them back into left and right.
                    lre = (re[k] + re[k2]) / 2f; lim = (im[k] - im[k2]) / 2f
                    rre = (im[k] + im[k2]) / 2f; rim = -(re[k] - re[k2]) / 2f
                } else {
                    lre = re[k]; lim = im[k]; rre = lre; rim = lim
                }
                val mid = hypot((lre + rre) / 2f, (lim + rim) / 2f)
                val v = if (stereo && kind != SpecKind.MID) {
                    val lm = hypot(lre, lim)
                    val rm = hypot(rre, rim)
                    if (kind == SpecKind.CENTER) {
                        // Vocals sit in the middle: only what both channels share survives.
                        // Phase counts too: identical (centred) content keeps full strength, content that differs
                        // between the channels is cut hard.
                        val diff = hypot(lre - rre, lim - rim)
                        val same = (1f - diff / (lm + rm + 1e-9f)).coerceIn(0f, 1f)
                        mid * same * same * same
                    } else {
                        // Center-panned sources (vocals, kick, bass) cancel; hard-panned guitars survive.
                        max(lm, rm) - 0.9f * min(lm, rm)
                    }
                } else mid
                row[k] = if (kind == SpecKind.MID) ln(1f + 10f * v) else v
                num += logK[k] * mid
                den += mid
            }
            centroid[f] = if (den > 1e-6f) exp(num / den) else 1f
            if (f % 256 == 0) progress(f.toFloat() / nFrames)
        }
        return Spec(lg, centroid)
    }

    // ---------------------------------------------------------------- features

    private fun fluxRows(rows: Array<FloatArray>, k0: Int, k1: Int): FloatArray {
        val out = FloatArray(rows.size)
        for (f in 1 until rows.size) {
            var s = 0f
            val a = rows[f]; val b = rows[f - 1]
            for (k in k0 until k1) {
                val d = a[k] - b[k]
                if (d > 0f) s += d
            }
            out[f] = s
        }
        return out
    }

    private fun median(a: FloatArray, n: Int): Float {
        for (i in 1 until n) {
            val v = a[i]
            var j = i - 1
            while (j >= 0 && a[j] > v) { a[j + 1] = a[j]; j-- }
            a[j + 1] = v
        }
        return a[n / 2]
    }

    /**
     * Harmonic/percussive split with soft masks. Steady tones are smooth along time, drum hits are smooth
     * along frequency; a median in each direction estimates both, and the share of each sets the mask.
     * Returns the chosen part for bins k0 until k1, in the same units as [lg].
     */
    private fun hpss(lg: Array<FloatArray>, k0: Int, k1: Int, logUnits: Boolean, keepHarmonic: Boolean): Array<FloatArray> {
        val nF = lg.size
        val width = k1 - k0
        val m = Array(nF) { f -> FloatArray(width) { k -> if (logUnits) exp(lg[f][k0 + k]) - 1f else lg[f][k0 + k] } }
        val wT = 8
        val wF = 8
        val harm = Array(nF) { FloatArray(width) }
        val buf = FloatArray(2 * max(wT, wF) + 1)
        for (f in 0 until nF) {
            val a = max(0, f - wT)
            val b = min(nF - 1, f + wT)
            for (k in 0 until width) {
                for (j in a..b) buf[j - a] = m[j][k]
                harm[f][k] = median(buf, b - a + 1)
            }
        }
        val out = Array(nF) { FloatArray(width) }
        for (f in 0 until nF) {
            for (k in 0 until width) {
                val a = max(0, k - wF)
                val b = min(width - 1, k + wF)
                for (j in a..b) buf[j - a] = m[f][j]
                val perc = median(buf, b - a + 1)
                val h2 = harm[f][k] * harm[f][k]
                val p2 = perc * perc
                val maskH = h2 / (h2 + p2 + 1e-12f)
                val v = m[f][k] * (if (keepHarmonic) maskH else 1f - maskH)
                out[f][k] = if (logUnits) ln(1f + v) else v
            }
        }
        return out
    }

    private fun timeMedian(lg: Array<FloatArray>, k0: Int, k1: Int, w: Int): Array<FloatArray> {
        val nF = lg.size
        val width = k1 - k0
        val out = Array(nF) { FloatArray(width) }
        val buf = FloatArray(2 * w + 1)
        for (f in 0 until nF) {
            val a = max(0, f - w)
            val b = min(nF - 1, f + w)
            val cnt = b - a + 1
            for (k in 0 until width) {
                for (j in 0 until cnt) buf[j] = lg[a + j][k0 + k]
                out[f][k] = median(buf, cnt)
            }
        }
        return out
    }

    private class Seg(val start: Int, var end: Int, val pitch: Float)

    /**
     * Per-frame melody pitch (MIDI) or -1 where nothing is clearly sung/played. Harmonic salience over
     * candidate pitches, a Viterbi path that prefers small pitch steps, then a loudness-based voicing gate.
     */
    private fun melodyContour(h: Array<FloatArray>, k0: Int, binHz: Float, midiLo: Int, midiHi: Int): IntArray {
        val nF = h.size
        val width = h[0].size
        val nC = midiHi - midiLo + 1
        val harmonics = 8
        val bins = Array(nC) { c ->
            val f0 = 440f * 2f.pow((midiLo + c - 69) / 12f)
            IntArray(harmonics) { hh -> ((hh + 1) * f0 / binHz).roundToInt() - k0 }
        }
        val weight = FloatArray(harmonics) { 0.85f.pow(it) }
        val sal = Array(nF) { FloatArray(nC) }
        val best = FloatArray(nF)
        for (f in 0 until nF) {
            val row = h[f]
            for (c in 0 until nC) {
                var sum = 0f
                for (hh in 0 until harmonics) {
                    val kb = bins[c][hh]
                    if (kb in 1 until width - 1) sum += max(row[kb - 1], max(row[kb], row[kb + 1])) * weight[hh]
                }
                sal[f][c] = sum
            }
            // A pitch gets credit only for standing out from the other candidates in this frame.
            var mean = 0f
            for (c in 0 until nC) mean += sal[f][c]
            mean /= nC
            for (c in 0 until nC) sal[f][c] = max(0f, sal[f][c] - mean)
            best[f] = sal[f].max()
        }
        // Viterbi over pitch: staying is free, moving costs more the further it goes (octave jumps cost most).
        val scale = (best.sorted()[(nF * 0.9f).toInt().coerceAtMost(nF - 1)] + 1e-6f)
        val jump = 0.25f * scale
        val score = Array(nF) { FloatArray(nC) }
        val from = Array(nF) { IntArray(nC) }
        for (c in 0 until nC) score[0][c] = sal[0][c]
        for (f in 1 until nF) {
            for (c in 0 until nC) {
                var bs = -1e30f
                var bp = c
                for (q in max(0, c - 12) until min(nC, c + 13)) {
                    val v = score[f - 1][q] - jump * min(abs(c - q), 6) / 6f * (if (abs(c - q) > 0) 1f else 0f)
                    if (v > bs) { bs = v; bp = q }
                }
                score[f][c] = bs + sal[f][c]
                from[f][c] = bp
            }
        }
        val path = IntArray(nF)
        var cur = 0
        for (c in 1 until nC) if (score[nF - 1][c] > score[nF - 1][cur]) cur = c
        for (f in nF - 1 downTo 0) { path[f] = cur; cur = from[f][cur] }
        // Only frames where the chosen pitch is strong enough count as sung/played.
        val thr = 0.3f * scale
        val out = IntArray(nF) { f -> if (sal[f][path[f]] >= thr) midiLo + path[f] else -1 }
        // Drop voiced blips shorter than 3 frames and fill 1-2 frame holes.
        var f = 0
        while (f < nF) {
            var e = f
            while (e < nF && (out[e] >= 0) == (out[f] >= 0)) e++
            val len = e - f
            if (out[f] >= 0 && len < 3) for (i in f until e) out[i] = -1
            else if (out[f] < 0 && len <= 2 && f > 0 && e < nF) for (i in f until e) out[i] = out[f - 1]
            f = e
        }
        return out
    }

    /** Cuts a melody contour into notes at pitch changes, silences and loudness re-attacks. */
    private fun segmentContour(c: IntArray, reattack: BooleanArray, nF: Int): List<Seg> {
        val segs = ArrayList<Seg>()
        var start = -1
        val recent = ArrayList<Int>()
        var off = 0
        var diff = 0
        fun refPitch(): Int = recent.sorted()[recent.size / 2]
        fun close(endFrame: Int) {
            if (start >= 0 && endFrame - start + 1 >= 4) segs.add(Seg(start, endFrame, refPitch().toFloat()))
            start = -1; recent.clear(); off = 0; diff = 0
        }
        for (f in 0 until nF) {
            val p = c[f]
            if (p < 0) {
                if (start >= 0 && ++off >= 3) close(f - off)
                continue
            }
            off = 0
            if (start < 0) { start = f; recent.add(p); continue }
            if (abs(p - refPitch()) >= 1) diff++ else diff = 0
            if (diff >= 3) {
                val newStart = f - 2
                val keep = Seg(start, newStart - 1, refPitch().toFloat())
                if (keep.end - keep.start + 1 >= 4) segs.add(keep)
                start = newStart; recent.clear(); for (i in newStart..f) recent.add(c[i].coerceAtLeast(0)); diff = 0
                continue
            }
            if (reattack[f] && f - start >= 6) {
                segs.add(Seg(start, f - 1, refPitch().toFloat()))
                start = f; recent.clear(); recent.add(p); diff = 0
                continue
            }
            recent.add(p)
            if (recent.size > 10) recent.removeAt(0)
        }
        if (start >= 0) close(nF - 1 - off)
        return segs
    }

    /** Harmonic-summation pitch estimate per frame, as MIDI note numbers. */
    private fun pitchTrack(h: Array<FloatArray>, k0: Int, binHz: Float, midiLo: Int, midiHi: Int): IntArray {
        val width = h[0].size
        val nCand = midiHi - midiLo + 1
        val harmonics = 6
        val bins = Array(nCand) { c ->
            val f0 = 440f * 2f.pow((midiLo + c - 69) / 12f)
            IntArray(harmonics) { hh -> ((hh + 1) * f0 / binHz).roundToInt() - k0 }
        }
        val weight = FloatArray(harmonics) { 1f / sqrt(it + 1f) }
        val out = IntArray(h.size)
        for (f in h.indices) {
            val row = h[f]
            var best = -1f
            var bi = 0
            for (c in 0 until nCand) {
                var s = 0f
                for (hh in 0 until harmonics) {
                    val kb = bins[c][hh]
                    if (kb in 1 until width - 1) s += max(row[kb - 1], max(row[kb], row[kb + 1])) * weight[hh]
                }
                if (s > best) { best = s; bi = c }
            }
            out[f] = midiLo + bi
        }
        return out
    }

    /**
     * How long a note keeps sounding after its onset, or 0 if it is short. The note is over when the
     * loudness falls well below its level just after the attack, or when the next note starts.
     */
    private fun holdDuration(energy: FloatArray, frame: Int, nextFrame: Int, fps: Float): Float {
        val n = energy.size
        if (frame + 6 >= n) return 0f
        var ref = 0f
        for (f in frame + 1..min(n - 1, frame + 4)) ref = max(ref, energy[f])
        if (ref <= 0f) return 0f
        val limit = min(min(n - 1, nextFrame - 2), frame + (6f * fps).toInt())
        var end = frame + 4
        while (end < limit && energy[end + 1] >= 0.35f * ref) end++
        val dur = (end - frame) / fps
        return if (dur >= MIN_HOLD_SEC) dur else 0f
    }

    const val MIN_HOLD_SEC = 0.45f

    // ---------------------------------------------------------------- peaks and grid

    private fun pickPeaks(flux: FloatArray, meanMul: Float, halfWin: Int, gap: Int, minRel: Float = 0f): List<Peak> {
        val n = flux.size
        val floor = if (minRel > 0f) flux.sortedArray()[(n * 0.98f).toInt().coerceAtMost(n - 1)] * minRel else 0f
        val prefix = DoubleArray(n + 1)
        for (i in 0 until n) prefix[i + 1] = prefix[i] + flux[i]
        val gmean = (prefix[n] / n).toFloat()
        val out = ArrayList<Peak>()
        for (i in 1 until n - 1) {
            val lo = max(0, i - halfWin)
            val hi = min(n, i + halfWin + 1)
            val lmean = ((prefix[hi] - prefix[lo]) / (hi - lo)).toFloat()
            val v = flux[i]
            if (v <= lmean * meanMul + 0.1f * gmean || v < floor) continue
            var isMax = true
            for (j in max(0, i - gap)..min(n - 1, i + gap)) if (flux[j] > v) { isMax = false; break }
            if (!isMax) continue
            val a = flux[i - 1]; val c = flux[i + 1]
            val den = a - 2f * v + c
            val d = if (den < -1e-9f) (0.5f * (a - c) / den).coerceIn(-0.5f, 0.5f) else 0f
            out.add(Peak(i + d, i, v / max(gmean, 1e-6f)))
        }
        return out
    }

    private fun fitGrid(flux: FloatArray, peaks: List<Peak>, fps: Float): Grid {
        val none = Grid(0f, false, 1f, 0f)
        val n = flux.size
        if (peaks.size < 8) return none
        val gmean = flux.average().toFloat()
        val x = FloatArray(n) { flux[it] - gmean }
        val minLag = max(2, (fps * 60f / 180f).toInt())
        val maxLag = (fps * 60f / 70f).toInt()
        if (maxLag + 2 >= n) return none
        val sc = FloatArray(maxLag + 2)
        for (lag in minLag..maxLag) {
            var s = 0f
            for (i in lag until n) s += x[i] * x[i - lag]
            s /= (n - lag)
            val z = ln(60f * fps / lag / 120f) / 0.6f
            sc[lag] = s * exp(-0.5f * z * z) // gentle preference for tempos near 120
        }
        var bl = minLag
        for (l in minLag..maxLag) if (sc[l] > sc[bl]) bl = l
        var p = bl.toFloat()
        if (bl > minLag && bl < maxLag) {
            val a = sc[bl - 1]; val b = sc[bl]; val c = sc[bl + 1]
            val den = a - 2f * b + c
            if (den != 0f) p = bl + 0.5f * (a - c) / den
        }
        // Fine search: slide the period +-3% and the phase until the beat comb sits on the onsets.
        val sm = FloatArray(n) { i -> 0.25f * flux[max(0, i - 1)] + 0.5f * flux[i] + 0.25f * flux[min(n - 1, i + 1)] }
        var bestS = -1e9f; var bestO = 0f; var bestP = p
        var d = -0.03f
        while (d <= 0.0301f) {
            val pp = p * (1f + d)
            var o = 0f
            while (o < pp) {
                var s = 0f; var cnt = 0; var k = 0
                while (true) {
                    val fi = (o + k * pp).roundToInt()
                    if (fi >= n) break
                    s += sm[fi]; cnt++; k++
                }
                if (cnt > 0 && s / cnt > bestS) { bestS = s / cnt; bestO = o; bestP = pp }
                o += 0.5f
            }
            d += 0.001f
        }
        p = bestP
        var o = bestO
        // Pick the beat subdivision that the strong onsets line up with best.
        val sorted = peaks.map { it.strength }.sorted()
        val med = sorted[sorted.size / 2]
        val strong = peaks.filter { it.strength >= med }
        fun cover(st: Float): Float {
            var ok = 0
            for (pk in strong) if (abs(pk.pos - (o + ((pk.pos - o) / st).roundToInt() * st)) <= 0.15f * st) ok++
            return ok.toFloat() / strong.size
        }
        var bestSc = -1f
        var step = p / 2f
        for (div in 1..4) {
            val sc2 = (cover(p / div) - 0.3f) / 0.7f
            if (sc2 > bestSc + 0.03f) { bestSc = sc2; step = p / div }
        }
        val snap = bestSc >= 0.5f
        if (snap) {
            // Least-squares refit removes tempo drift over a long song.
            repeat(4) {
                var cnt = 0; var sg = 0.0; var sf = 0.0
                val gl = ArrayList<Double>(); val fl = ArrayList<Double>()
                for (pk in strong) {
                    val gi = ((pk.pos - o) / step).roundToInt()
                    if (abs(pk.pos - (o + gi * step)) <= 0.15f * step) {
                        gl.add(gi.toDouble()); fl.add(pk.pos.toDouble()); sg += gi; sf += pk.pos; cnt++
                    }
                }
                if (cnt >= 8) {
                    val gm = sg / cnt; val fm = sf / cnt
                    var cov = 0.0; var vr = 0.0
                    for (i in 0 until cnt) { cov += (gl[i] - gm) * (fl[i] - fm); vr += (gl[i] - gm) * (gl[i] - gm) }
                    if (vr > 0.0) { step = (cov / vr).toFloat(); o = (fm - step * gm).toFloat() }
                }
            }
        }
        return Grid(60f * fps / p, snap, step, o)
    }

    private fun toRaw(peaks: List<Peak>, grid: Grid?, minGapSec: Float, keepOffGrid: Boolean, tOf: (Float) -> Float): List<Raw> {
        if (peaks.isEmpty()) return emptyList()
        val sorted = peaks.map { it.strength }.sorted()
        val med = sorted[sorted.size / 2]
        val map = HashMap<Long, Raw>()
        for (pk in peaks) {
            val key: Long
            val t: Float
            if (grid != null && grid.snap) {
                val gi = ((pk.pos - grid.offset) / grid.step).roundToInt()
                val gf = grid.offset + gi * grid.step
                if (abs(pk.pos - gf) <= 0.15f * grid.step) { key = gi.toLong(); t = tOf(gf) }
                else if (keepOffGrid || pk.strength >= 1.2f * med) { key = 1_000_000L + pk.frame; t = tOf(pk.pos) }
                else continue
            } else {
                key = 1_000_000L + pk.frame; t = tOf(pk.pos)
            }
            val old = map[key]
            if (old == null || old.strength < pk.strength) map[key] = Raw(t, pk.strength, pk.frame)
        }
        val keep = ArrayList<Raw>()
        for (r in map.values.sortedByDescending { it.strength }) {
            if (keep.none { abs(it.t - r.t) < minGapSec }) keep.add(r)
        }
        return keep.sortedBy { it.t }
    }

    // ---------------------------------------------------------------- lanes

    /** Splits values into 4 lanes at their quartiles; equal values always share a lane. */
    /** Spreads values over [groups] lanes by rank; identical values always share a lane. */
    private fun lanesByThreshold(values: FloatArray, groups: Int = 4, firstLane: Int = 0): IntArray {
        val n = values.size
        if (n == 0) return IntArray(0)
        val s = values.sortedArray()
        fun boundary(target: Int): Float {
            // the value change closest to the wanted rank
            var best = -1
            for (d in 0 until n) {
                for (i in intArrayOf(target - d, target + d)) {
                    if (i in 1 until n && s[i] != s[i - 1]) { best = i; break }
                }
                if (best >= 0) break
            }
            return if (best >= 0) s[best] else Float.MAX_VALUE
        }
        val cuts = FloatArray(groups - 1) { boundary(n * (it + 1) / groups) }
        return IntArray(n) { i -> firstLane + cuts.count { values[i] >= it } }
    }

    private fun antiRepeat(lane: IntArray): IntArray {
        for (i in 3 until lane.size) {
            if (lane[i] == lane[i - 1] && lane[i] == lane[i - 2] && lane[i] == lane[i - 3])
                lane[i] = if (lane[i] < 3) lane[i] + 1 else lane[i] - 1
        }
        return lane
    }
}
