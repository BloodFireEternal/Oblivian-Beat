import com.oblivian.beat.analysis.Separator
import com.oblivian.beat.analysis.StemModel
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

fun check(cond: Boolean, msg: String) { if (!cond) { println("FAIL: $msg"); System.exit(1) } }

/** Pretends to be the neural model: "vocals" = half the mix, "drums" = the other half, rest silent. */
class FakeModel(override val segmentSamples: Int) : StemModel {
    override val stemNames = listOf("drums", "bass", "other", "vocals", "guitar", "piano")
    var calls = 0
    override fun run(mix: FloatArray): Array<FloatArray> {
        calls++
        return Array(6) { s -> if (s == 0 || s == 3) FloatArray(mix.size) { mix[it] * 0.5f } else FloatArray(mix.size) }
    }
}

fun main() {
    for ((rate, channels, seconds) in listOf(Triple(48000, 2, 23), Triple(44100, 2, 17), Triple(22050, 1, 9))) {
        val frames = rate * seconds
        val pcm = ShortArray(frames * channels)
        for (i in 0 until frames) for (c in 0 until channels) {
            val v = 0.5 * sin(2 * PI * 440 * i / rate) + 0.2 * sin(2 * PI * (1000 + 300 * c) * i / rate)
            pcm[i * channels + c] = (v * 30000).toInt().toShort()
        }
        val model = FakeModel(88200) // 2 s segments so the test crosses many seams
        var lastDone = 0
        val stems = Separator.separate(pcm, channels, rate, model, setOf("vocals", "drums")) { d, t -> lastDone = d; check(d <= t, "progress") }
        val total = Math.ceil(frames.toDouble() * 44100 / rate).toInt()
        val v = stems.getValue("vocals").pcm
        check(v.size == total * 2, "length ${v.size} vs ${total * 2}")
        var worst = 0.0
        var worstAt = 0
        for (pos in 0 until total - 4) {
            val t = pos / 44100.0
            val l = 0.5 * (0.5 * sin(2 * PI * 440 * t) + 0.2 * sin(2 * PI * 1000 * t))
            val r = 0.5 * (0.5 * sin(2 * PI * 440 * t) + 0.2 * sin(2 * PI * (if (channels > 1) 1300 else 1000) * t))
            val el = abs(v[2 * pos] / 32767.0 - l * 30000 / 32767.0 * 1.0)
            val er = abs(v[2 * pos + 1] / 32767.0 - r * 30000 / 32767.0 * 1.0)
            val e = maxOf(el, er)
            if (e > worst) { worst = e; worstAt = pos }
        }
        println("rate $rate ch $channels: ${model.calls} segments, worst sample error ${"%.5f".format(worst)} at $worstAt of $total")
        check(worst < 0.004, "overlap-add or resampling drifted")
        check(lastDone == model.calls, "progress count")
    }
    println("Separator OK")
}
