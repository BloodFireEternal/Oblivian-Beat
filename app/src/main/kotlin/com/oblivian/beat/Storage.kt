package com.oblivian.beat

import android.content.Context
import android.net.Uri
import com.oblivian.beat.analysis.Analysis
import com.oblivian.beat.analysis.Note
import com.oblivian.beat.analysis.Target
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Small settings and best-score store. */
class Prefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("beat", Context.MODE_PRIVATE)
    var latencyMs: Int
        get() = sp.getInt("latencyMs", 0)
        set(v) { sp.edit().putInt("latencyMs", v).apply() }
    fun best(key: String): Int = sp.getInt("best_$key", 0)
    fun saveBest(key: String, score: Int) { if (score > best(key)) sp.edit().putInt("best_$key", score).apply() }
}

/** Analysis results are cached so a song is only analyzed once per mode. */
object ChartCache {
    private const val VERSION = 1

    fun key(uri: Uri, target: Target): String =
        Integer.toHexString("$uri|${target.name}|v$VERSION".hashCode())

    private fun file(ctx: Context, key: String) = File(File(ctx.filesDir, "charts").apply { mkdirs() }, "$key.json")

    fun load(ctx: Context, key: String): Analysis? = try {
        val f = file(ctx, key)
        if (!f.exists()) null else {
            val o = JSONObject(f.readText())
            val arr = o.getJSONArray("notes")
            val notes = ArrayList<Note>(arr.length())
            for (i in 0 until arr.length()) {
                val a = arr.getJSONArray(i)
                notes.add(Note(a.getDouble(0).toFloat(), a.getInt(1), a.getDouble(2).toFloat()))
            }
            Analysis(Target.valueOf(o.getString("target")), o.getDouble("bpm").toFloat(), o.getDouble("dur").toFloat(), notes)
        }
    } catch (e: Exception) { null }

    fun save(ctx: Context, key: String, a: Analysis) {
        try {
            val arr = JSONArray()
            for (n in a.notes) arr.put(JSONArray().put(n.t.toDouble()).put(n.lane).put(n.strength.toDouble()))
            val o = JSONObject().put("target", a.target.name).put("bpm", a.bpm.toDouble())
                .put("dur", a.durationSec.toDouble()).put("notes", arr)
            file(ctx, key).writeText(o.toString())
        } catch (_: Exception) { }
    }
}
