package com.oblivian.beat

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import kotlin.math.max
import kotlin.math.min

/**
 * Streams decoded PCM through AudioTrack and reports the playback position from the audio clock,
 * so notes are timed against what is actually being played rather than a wall clock.
 * Position includes [leadInSec] of silence at the start.
 */
class SongPlayer(
    private val pcm: ShortArray,
    private val channels: Int,
    private val sampleRate: Int,
    val leadInSec: Float = 2.5f
) {
    private var track: AudioTrack? = null
    private var thread: Thread? = null
    @Volatile private var running = false

    fun start() {
        val mask = if (channels == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, mask, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(mask)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(max(minBuf, 4096 * 2))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .build()
        track = t
        running = true
        t.play()
        thread = Thread {
            val silence = ShortArray(4096)
            var leftover = (leadInSec * sampleRate).toInt() * channels
            while (running && leftover > 0) {
                val w = t.write(silence, 0, min(silence.size, leftover))
                if (w < 0) return@Thread
                leftover -= w
            }
            var pos = 0
            while (running && pos < pcm.size) {
                val w = t.write(pcm, pos, min(4096, pcm.size - pos))
                if (w < 0) break
                pos += w
            }
        }.also { it.isDaemon = true; it.start() }
    }

    /** Seconds of audio actually reaching the output, including the lead-in. */
    fun positionSec(): Float {
        val t = track ?: return 0f
        val ts = AudioTimestamp()
        val frames: Double = if (t.getTimestamp(ts)) {
            ts.framePosition + (System.nanoTime() - ts.nanoTime) * sampleRate / 1e9
        } else {
            (t.playbackHeadPosition.toLong() and 0xFFFFFFFFL).toDouble()
        }
        return max(0.0, frames / sampleRate).toFloat()
    }

    fun stop() {
        running = false
        thread?.join(300)
        track?.let {
            try { it.pause(); it.flush() } catch (_: IllegalStateException) {}
            it.release()
        }
        track = null
    }

    companion object {
        /** A metronome click track used for timing calibration. Returns PCM and the click times. */
        fun clickTrack(sampleRate: Int, clicks: Int, intervalSec: Float): Pair<ShortArray, List<Float>> {
            val total = ((clicks + 2) * intervalSec * sampleRate).toInt()
            val pcm = ShortArray(total)
            val times = ArrayList<Float>()
            val len = (0.03f * sampleRate).toInt()
            for (c in 0 until clicks) {
                val start = ((c + 1) * intervalSec * sampleRate).toInt()
                times.add(start.toFloat() / sampleRate)
                for (i in 0 until len) {
                    if (start + i >= total) break
                    val env = 1f - i.toFloat() / len
                    pcm[start + i] = (kotlin.math.sin(2.0 * Math.PI * 1500.0 * i / sampleRate) * env * 20000).toInt().toShort()
                }
            }
            return Pair(pcm, times)
        }
    }
}
