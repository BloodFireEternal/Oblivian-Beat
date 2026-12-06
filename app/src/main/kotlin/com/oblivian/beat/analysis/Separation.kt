package com.oblivian.beat.analysis

import kotlin.math.max
import kotlin.math.min

/** A neural stem-splitting model. Input and output are planar stereo: left samples, then right samples. */
interface StemModel {
    val segmentSamples: Int
    val stemNames: List<String>
    /** [mix] has 2 * segmentSamples floats; returns one 2 * segmentSamples array per stem. */
    fun run(mix: FloatArray): Array<FloatArray>
}

/** One separated stem as 44.1 kHz interleaved stereo 16-bit PCM. */
class Stem(val pcm: ShortArray) {
    val sampleRate get() = Separator.SAMPLE_RATE
    val channels get() = 2
}

/**
 * Runs a [StemModel] over a whole song in overlapping segments and stitches the results with a
 * linear cross-fade, the same scheme the model's reference code uses. Only the wanted stems are kept
 * so a long song does not need gigabytes of memory.
 */
object Separator {
    const val SAMPLE_RATE = 44100

    fun separate(
        pcm: ShortArray, channels: Int, sampleRate: Int, model: StemModel, wanted: Set<String>,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): Map<String, Stem> {
        val n = model.segmentSamples
        val overlap = n / 4
        val stride = n - overlap
        val srcFrames = pcm.size / channels
        val total = Math.ceil(srcFrames.toDouble() * SAMPLE_RATE / sampleRate).toInt()
        val segments = max(1, Math.ceil(max(0, total - overlap).toDouble() / stride).toInt())

        val idx = wanted.associateWith { model.stemNames.indexOf(it) }
        require(idx.values.none { it < 0 }) { "Model has no stem named ${wanted.filter { idx[it]!! < 0 }}" }
        val out = wanted.associateWith { ShortArray(total * 2) }
        val acc = wanted.associateWith { Array(2) { FloatArray(n) } }   // [stem][channel][n]
        val wacc = FloatArray(n)
        val mix = FloatArray(2 * n)
        val fadeIn = FloatArray(overlap) { (it + 0.5f) / overlap }

        var written = 0 // output samples already finalized
        for (seg in 0 until segments) {
            val start = seg * stride
            fillSegment(pcm, channels, sampleRate, start, n, mix)
            val result = model.run(mix)
            val first = seg == 0
            val last = seg == segments - 1
            for (i in 0 until n) {
                var w = 1f
                if (!first && i < overlap) w = fadeIn[i]
                if (!last && i >= n - overlap) w = min(w, fadeIn[n - 1 - i])
                wacc[i] += w
                for ((name, si) in idx) {
                    val r = result[si]
                    val a = acc.getValue(name)
                    a[0][i] += r[i] * w
                    a[1][i] += r[n + i] * w
                }
            }
            // Everything before the next segment starts is final.
            val finalCount = if (last) n else stride
            for (i in 0 until finalCount) {
                val pos = start + i
                if (pos >= total) break
                val w = max(wacc[i], 1e-6f)
                for (name in wanted) {
                    val a = acc.getValue(name)
                    val o = out.getValue(name)
                    o[2 * pos] = toShort(a[0][i] / w)
                    o[2 * pos + 1] = toShort(a[1][i] / w)
                }
                written = pos + 1
            }
            if (!last) { // slide the overlap region to the front for the next segment
                for (name in wanted) {
                    val a = acc.getValue(name)
                    for (c in 0..1) {
                        System.arraycopy(a[c], stride, a[c], 0, overlap)
                        java.util.Arrays.fill(a[c], overlap, n, 0f)
                    }
                }
                System.arraycopy(wacc, stride, wacc, 0, overlap)
                java.util.Arrays.fill(wacc, overlap, n, 0f)
            }
            onProgress(seg + 1, segments)
        }
        check(written >= total || total == 0) { "Separation ended early" }
        return out.mapValues { Stem(it.value) }
    }

    private fun toShort(v: Float): Short = (v.coerceIn(-1f, 1f) * 32767f).toInt().toShort()

    /** Fills [buf] with 44.1 kHz planar stereo starting at output sample [start], resampling linearly. */
    internal fun fillSegment(pcm: ShortArray, channels: Int, srcRate: Int, start: Int, n: Int, buf: FloatArray) {
        val frames = pcm.size / channels
        val ratio = srcRate.toDouble() / SAMPLE_RATE
        for (i in 0 until n) {
            val pos = (start + i) * ratio
            val i0 = pos.toInt()
            if (i0 >= frames) { buf[i] = 0f; buf[n + i] = 0f; continue }
            val i1 = min(i0 + 1, frames - 1)
            val f = (pos - i0).toFloat()
            val l = sample(pcm, channels, i0, 0) * (1f - f) + sample(pcm, channels, i1, 0) * f
            val r = if (channels > 1) sample(pcm, channels, i0, 1) * (1f - f) + sample(pcm, channels, i1, 1) * f else l
            buf[i] = l
            buf[n + i] = r
        }
    }

    private fun sample(pcm: ShortArray, channels: Int, frame: Int, ch: Int) = pcm[frame * channels + ch] / 32768f
}
