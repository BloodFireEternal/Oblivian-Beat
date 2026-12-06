package com.oblivian.beat

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder
import kotlin.math.max

/** Decoded 16-bit PCM, interleaved, 1 or 2 channels. */
class DecodedAudio(val pcm: ShortArray, val channels: Int, val sampleRate: Int) {
    val durationSec: Float get() = pcm.size.toFloat() / channels / sampleRate
}

object AudioDecoder {
    fun decode(ctx: Context, uri: Uri, onProgress: (Float) -> Unit = {}): DecodedAudio {
        val extractor = MediaExtractor()
        extractor.setDataSource(ctx, uri, null)
        var track = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                track = i; format = f; break
            }
        }
        if (track < 0 || format == null) {
            extractor.release()
            throw IllegalArgumentException("That file has no audio track.")
        }
        extractor.selectTrack(track)
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        val codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()

        var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        val durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        var out = ShortArray(max(1 shl 20, ((durationUs / 1e6) * sampleRate * channels).toInt() + sampleRate * channels))
        var n = 0
        val info = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        try {
            while (!outputDone) {
                if (!inputDone) {
                    val ib = codec.dequeueInputBuffer(10_000)
                    if (ib >= 0) {
                        val buf = codec.getInputBuffer(ib)!!
                        val size = extractor.readSampleData(buf, 0)
                        if (size < 0) {
                            codec.queueInputBuffer(ib, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            codec.queueInputBuffer(ib, 0, size, extractor.sampleTime, 0)
                            if (durationUs > 0) onProgress((extractor.sampleTime.toFloat() / durationUs).coerceIn(0f, 1f))
                            extractor.advance()
                        }
                    }
                }
                val ob = codec.dequeueOutputBuffer(info, 10_000)
                if (ob >= 0) {
                    if (info.size > 0) {
                        val buf = codec.getOutputBuffer(ob)!!
                        buf.position(info.offset)
                        buf.limit(info.offset + info.size)
                        val sb = buf.order(ByteOrder.nativeOrder()).asShortBuffer()
                        val cnt = sb.remaining()
                        if (n + cnt > out.size) out = out.copyOf(max(out.size * 2, n + cnt))
                        sb.get(out, n, cnt)
                        n += cnt
                    }
                    codec.releaseOutputBuffer(ob, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                } else if (ob == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = codec.outputFormat
                    channels = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    sampleRate = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                }
            }
        } finally {
            codec.stop(); codec.release(); extractor.release()
        }

        if (channels > 2) { // keep the front left/right channels only
            val frames = n / channels
            val stereo = ShortArray(frames * 2)
            for (i in 0 until frames) {
                stereo[2 * i] = out[i * channels]
                stereo[2 * i + 1] = out[i * channels + 1]
            }
            return DecodedAudio(stereo, 2, sampleRate)
        }
        return DecodedAudio(if (n == out.size) out else out.copyOf(n), channels, sampleRate)
    }
}
