package com.claude.videoeditor.engine

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.nio.ByteOrder

/**
 * Fast audio decoder shared by [Analyzer], [Waveform], [BeatDetector] and [Captioner].
 *
 * Decodes the first audio track of [uri] between [startMs] and [endMs] (source time) and delivers
 * MONO float samples (-1..1, channels averaged) in blocks to [onBlock] together with the source
 * time (µs) of the first sample of the block. Must be called off the main thread.
 *
 * @return the sample rate of the decoded audio, or null if the file has no decodable audio track.
 */
internal object PcmDecoder {

    fun interface BlockConsumer {
        /** @return false to stop decoding early. */
        fun onBlock(samples: FloatArray, count: Int, firstSampleTimeUs: Long, sampleRate: Int): Boolean
    }

    fun hasAudio(context: Context, uri: Uri): Boolean {
        val ex = MediaExtractor()
        return try {
            ex.setDataSource(context, uri, null)
            (0 until ex.trackCount).any { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
        } catch (_: Exception) { false } finally { ex.release() }
    }

    fun decode(
        context: Context,
        uri: Uri,
        startMs: Long,
        endMs: Long,
        progress: (Float) -> Unit = {},
        consumer: BlockConsumer,
    ): Int? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var track = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) { track = i; format = f; break }
            }
            if (track < 0 || format == null) return null
            extractor.selectTrack(track)
            val startUs = startMs.coerceAtLeast(0) * 1000
            val durUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else Long.MAX_VALUE
            val endUs = if (endMs <= 0) durUs else minOf(endMs * 1000, durUs)
            if (startUs > 0) extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val mime = format.getString(MediaFormat.KEY_MIME)!!
            val c = MediaCodec.createDecoderByType(mime)
            codec = c
            c.configure(format, null, null, 0)
            c.start()
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            var isFloat = false
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var block = FloatArray(8192)
            var idle = 0
            val span = (endUs - startUs).coerceAtLeast(1).toFloat()
            while (!outputDone) {
                if (!inputDone) {
                    val inIdx = c.dequeueInputBuffer(2000)
                    if (inIdx >= 0) {
                        val buf = c.getInputBuffer(inIdx)!!
                        val size = extractor.readSampleData(buf, 0)
                        val t = extractor.sampleTime
                        if (size < 0 || t > endUs) {
                            c.queueInputBuffer(inIdx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            c.queueInputBuffer(inIdx, 0, size, t, 0)
                            extractor.advance()
                        }
                    }
                }
                val outIdx = c.dequeueOutputBuffer(info, 2000)
                when {
                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val of = c.outputFormat
                        sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                        isFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                            of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    }
                    outIdx >= 0 -> {
                        idle = 0
                        val out = c.getOutputBuffer(outIdx)
                        var keepGoing = true
                        if (out != null && info.size > 0) {
                            out.position(info.offset); out.limit(info.offset + info.size)
                            out.order(ByteOrder.LITTLE_ENDIAN)
                            val bytesPerSample = if (isFloat) 4 else 2
                            val frames = info.size / (bytesPerSample * channels)
                            if (block.size < frames) block = FloatArray(frames)
                            // skip frames before startUs
                            var first = 0
                            val t0 = info.presentationTimeUs
                            if (t0 < startUs) first = (((startUs - t0) * sampleRate) / 1_000_000L).toInt().coerceIn(0, frames)
                            var last = frames
                            val endFrame = ((endUs - t0) * sampleRate / 1_000_000L)
                            if (endFrame < last) last = endFrame.toInt().coerceAtLeast(first)
                            val n = last - first
                            if (n > 0) {
                                val inv = 1f / channels
                                if (isFloat) {
                                    val fb = out.asFloatBuffer()
                                    var idx = first * channels
                                    for (f in 0 until n) {
                                        var s = 0f
                                        for (ch in 0 until channels) s += fb.get(idx++)
                                        block[f] = s * inv
                                    }
                                } else {
                                    val sb = out.asShortBuffer()
                                    var idx = first * channels
                                    val k = inv / 32768f
                                    for (f in 0 until n) {
                                        var s = 0
                                        for (ch in 0 until channels) s += sb.get(idx++)
                                        block[f] = s * k
                                    }
                                }
                                val firstTimeUs = t0 + first * 1_000_000L / sampleRate
                                keepGoing = consumer.onBlock(block, n, firstTimeUs, sampleRate)
                            }
                            progress(((t0 - startUs) / span).coerceIn(0f, 1f))
                            if (t0 >= endUs) keepGoing = false
                        }
                        c.releaseOutputBuffer(outIdx, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 || !keepGoing) outputDone = true
                    }
                    else -> {
                        if (inputDone && ++idle > 500) outputDone = true // decoder stalled after EOS (~1s)
                    }
                }
            }
            progress(1f)
            return sampleRate
        } catch (e: Exception) {
            return null
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            try { extractor.release() } catch (_: Exception) {}
        }
    }

    /**
     * Decodes and resamples to [targetRate] mono 16-bit PCM (linear interpolation, with a simple
     * box pre-filter when downsampling). Returns null without audio.
     */
    fun decodeMono16(context: Context, uri: Uri, startMs: Long, endMs: Long, targetRate: Int, progress: (Float) -> Unit = {}): ShortArray? {
        val estimate = (((if (endMs > startMs) endMs - startMs else 60_000L) * targetRate) / 1000L).toInt().coerceIn(1024, 200_000_000)
        var out = ShortArray(estimate)
        var n = 0
        var pos = 0.0 // fractional read position in source samples, relative to accumulated source
        var srcCount = 0L
        var prev = 0f
        var acc = 0f; var accN = 0
        val rate = decode(context, uri, startMs, endMs, progress) { samples, count, _, sr ->
            val step = sr.toDouble() / targetRate
            for (i in 0 until count) {
                val s = samples[i]
                acc += s; accN++
                // emit outputs whose position falls between srcCount-1 and srcCount
                while (pos <= srcCount) {
                    val frac = (pos - (srcCount - 1)).toFloat().coerceIn(0f, 1f)
                    val v = if (step > 1.5) acc / accN else prev + (s - prev) * frac
                    if (step > 1.5) { acc = 0f; accN = 0 }
                    if (n >= out.size) out = out.copyOf(out.size * 2)
                    out[n++] = (v.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                    pos += step
                }
                prev = s
                srcCount++
            }
            true
        } ?: return null
        if (rate <= 0) return null
        return out.copyOf(n)
    }
}
