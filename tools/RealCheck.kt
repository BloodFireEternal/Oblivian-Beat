import com.oblivian.beat.analysis.*
import java.io.File

fun main(args: Array<String>) {
    val b = File(args[0]).readBytes()
    val pcm = ShortArray(b.size / 2) { ((b[2 * it].toInt() and 0xFF) or (b[2 * it + 1].toInt() shl 8)).toShort() }
    for (t in com.oblivian.beat.analysis.Target.values()) {
        val t0 = System.currentTimeMillis()
        val a = Analyzer.analyze(pcm, 2, 44100, t)
        println("${t.label}: bpm=%.1f notes=%d holds=%d (%d ms)".format(a.bpm, a.notes.size, a.notes.count { it.dur > 0 }, System.currentTimeMillis() - t0))
        File("${args[0]}.${t.name}.csv").writeText(a.notes.joinToString("\n") { "%.3f,%d,%.3f,%.3f".format(it.t, it.lane, it.strength, it.dur) })
    }
}
