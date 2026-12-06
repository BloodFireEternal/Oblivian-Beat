package com.oblivian.beat

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import com.oblivian.beat.analysis.StemModel
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.FloatBuffer

/** Downloads, stores and removes the stem-splitting model. */
object ModelManager {
    const val URL_STR = "https://huggingface.co/StemSplitio/htdemucs-6s-onnx/resolve/main/htdemucs_6s_fp16weights.onnx"
    const val SIZE_MB = 136
    private const val MIN_BYTES = 50_000_000L

    fun file(ctx: Context) = File(File(ctx.filesDir, "models").apply { mkdirs() }, "htdemucs_6s.onnx")
    fun installed(ctx: Context) = file(ctx).let { it.exists() && it.length() > MIN_BYTES }
    fun remove(ctx: Context) { file(ctx).delete() }

    /** Blocking. Reports 0..1. Throws on failure and leaves no half-written file behind. */
    fun download(ctx: Context, onProgress: (Float) -> Unit) {
        val target = file(ctx)
        val part = File(target.parentFile, target.name + ".part")
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(URL_STR).openConnection() as HttpURLConnection).apply {
                connectTimeout = 20000; readTimeout = 30000; instanceFollowRedirects = true
            }
            if (conn.responseCode !in 200..299) throw java.io.IOException("Download failed (HTTP ${conn.responseCode})")
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) onProgress(done.toFloat() / total)
                    }
                }
            }
            if (part.length() < MIN_BYTES) throw java.io.IOException("Download was incomplete")
            target.delete()
            if (!part.renameTo(target)) throw java.io.IOException("Could not save the model")
        } finally {
            conn?.disconnect()
            if (part.exists()) part.delete()
        }
    }
}

/** HT-Demucs 6-stem through ONNX Runtime. */
class OnnxStemModel(ctx: Context) : StemModel, AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val session: OrtSession
    private val inputName: String
    override val segmentSamples = 343980
    override val stemNames = listOf("drums", "bass", "other", "vocals", "guitar", "piano")

    init {
        val opts = OrtSession.SessionOptions().apply { setIntraOpNumThreads(4) }
        session = env.createSession(ModelManager.file(ctx).absolutePath, opts)
        inputName = session.inputNames.first()
    }

    override fun run(mix: FloatArray): Array<FloatArray> {
        val n = segmentSamples
        OnnxTensor.createTensor(env, FloatBuffer.wrap(mix), longArrayOf(1, 2, n.toLong())).use { input ->
            session.run(mapOf(inputName to input)).use { result ->
                val out = (result.get(0) as OnnxTensor).floatBuffer
                val per = 2 * n
                require(out.remaining() >= per * stemNames.size) { "Unexpected model output size" }
                return Array(stemNames.size) { s ->
                    FloatArray(per).also { out.position(s * per); out.get(it) }
                }
            }
        }
    }

    override fun close() { session.close() }
}
