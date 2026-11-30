package com.claude.videoeditor.engine

import android.content.Context
import android.graphics.Bitmap
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Base64
import com.claude.videoeditor.model.Clip
import java.io.ByteArrayOutputStream
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** On-device analysis: no network, no AI service needed. Call from a background thread. */
object Analyzer {

    data class Probe(val durationMs: Long, val width: Int, val height: Int, val hasAudio: Boolean)

    fun probe(context: Context, uri: Uri): Probe? = try {
        val r = MediaMetadataRetriever()
        r.setDataSource(context, uri)
        val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        var w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
        var h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
        val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        if (rot == 90 || rot == 270) { val t = w; w = h; h = t }
        val audio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) == "yes"
        r.release()
        if (dur <= 0) null else Probe(dur, w, h, audio)
    } catch (e: Exception) { null }

    fun frame(context: Context, uri: Uri, timeMs: Long, maxSide: Int): Bitmap? = try {
        val r = MediaMetadataRetriever()
        r.setDataSource(context, uri)
        val w0 = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 16
        val h0 = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 9
        val scale = maxSide.toFloat() / max(w0, h0)
        val bmp = r.getScaledFrameAtTime(
            timeMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
            (w0 * scale).toInt().coerceAtLeast(2), (h0 * scale).toInt().coerceAtLeast(2)
        )
        r.release()
        bmp
    } catch (e: Exception) { null }

    fun jpegBase64(bmp: Bitmap, quality: Int = 70): String {
        val bos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, bos)
        return Base64.encodeToString(bos.toByteArray(), Base64.NO_WRAP)
    }

    // ---------------------------------------------------------------- audio

    /** RMS level (0..1) per [windowMs] window over [startMs, endMs) of the source. Null if no audio. */
    fun audioLevels(context: Context, uri: Uri, startMs: Long, endMs: Long, windowMs: Long = 100, progress: (Float) -> Unit = {}): FloatArray? {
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
            val startUs = startMs * 1000
            val endUs = endMs * 1000
            val windowUs = windowMs * 1000
            val n = ((endUs - startUs) / windowUs + 1).toInt().coerceAtLeast(1)
            val sumSq = DoubleArray(n)
            val count = LongArray(n)
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)

            val c = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(format, null, null, 0)
            c.start()
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var isFloat = false
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var guard = 0
            while (!outputDone && guard < 2_000_000) {
                guard++
                if (!inputDone) {
                    val inIdx = c.dequeueInputBuffer(5000)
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
                val outIdx = c.dequeueOutputBuffer(info, 5000)
                if (outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val of = c.outputFormat
                    sampleRate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    isFloat = of.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        of.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                } else if (outIdx >= 0) {
                    val out = c.getOutputBuffer(outIdx)
                    if (out != null && info.size > 0) {
                        out.position(info.offset); out.limit(info.offset + info.size)
                        out.order(ByteOrder.LITTLE_ENDIAN)
                        val bytesPerSample = if (isFloat) 4 else 2
                        val frames = info.size / (bytesPerSample * channels)
                        val fb = if (isFloat) out.asFloatBuffer() else null
                        val sb = if (!isFloat) out.asShortBuffer() else null
                        for (f in 0 until frames) {
                            val tUs = info.presentationTimeUs + f * 1_000_000L / sampleRate
                            if (tUs < startUs || tUs >= endUs) continue
                            val w = ((tUs - startUs) / windowUs).toInt()
                            if (w !in 0 until n) continue
                            var v = 0.0
                            for (ch in 0 until channels) {
                                val s = if (fb != null) fb.get(f * channels + ch).toDouble()
                                else sb!!.get(f * channels + ch) / 32768.0
                                v += s * s
                            }
                            sumSq[w] += v / channels
                            count[w]++
                        }
                        progress(((info.presentationTimeUs - startUs).toFloat() / (endUs - startUs)).coerceIn(0f, 1f))
                    }
                    c.releaseOutputBuffer(outIdx, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
            return FloatArray(n) { if (count[it] > 0) sqrt(sumSq[it] / count[it]).toFloat() else 0f }
        } catch (e: Exception) {
            return null
        } finally {
            try { codec?.stop() } catch (_: Exception) {}
            try { codec?.release() } catch (_: Exception) {}
            extractor.release()
        }
    }

    private fun toDb(v: Float) = 20f * log10(max(v, 1e-5f))

    /**
     * Returns kept [start,end) ranges (source ms) after removing silences longer than [minSilenceMs].
     */
    fun removeSilenceRanges(context: Context, clip: Clip, minSilenceMs: Long = 700, padMs: Long = 150, progress: (Float) -> Unit = {}): List<Pair<Long, Long>> {
        val win = 50L
        val levels = audioLevels(context, Uri.parse(clip.uri), clip.startMs, clip.endMs, win, progress)
            ?: return listOf(clip.startMs to clip.endMs)
        val db = levels.map { toDb(it) }
        val sorted = db.sorted()
        val p10 = sorted[(sorted.size * 0.1).toInt().coerceIn(0, sorted.size - 1)]
        val median = sorted[sorted.size / 2]
        var thr = max(p10 + 8f, -50f)
        thr = min(thr, median - 4f)
        thr = min(thr, -24f)
        val silent = db.map { it < thr }
        val kept = mutableListOf<Pair<Long, Long>>()
        var i = 0
        var segStart = 0
        val minWins = (minSilenceMs / win).toInt()
        while (i < silent.size) {
            if (silent[i]) {
                var j = i
                while (j < silent.size && silent[j]) j++
                if (j - i >= minWins) {
                    if (i > segStart) kept += (segStart * win) to (i * win)
                    segStart = j
                }
                i = j
            } else i++
        }
        if (segStart < silent.size) kept += (segStart * win) to (silent.size * win)
        val total = clip.endMs - clip.startMs
        return kept.map { (a, b) ->
            (clip.startMs + (a - padMs).coerceAtLeast(0)) to (clip.startMs + (b + padMs).coerceAtMost(total))
        }.filter { it.second - it.first >= 300 }.ifEmpty { listOf(clip.startMs to clip.endMs) }
    }

    // ---------------------------------------------------------------- video

    private fun histogram(b: Bitmap): FloatArray {
        val w = b.width; val h = b.height
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        val hist = FloatArray(48)
        for (p in px) {
            hist[(p shr 16 and 0xFF) / 16]++
            hist[16 + (p shr 8 and 0xFF) / 16]++
            hist[32 + (p and 0xFF) / 16]++
        }
        val total = px.size.toFloat() * 3
        for (i in hist.indices) hist[i] /= total
        return hist
    }

    /** Visual change (0..1) between consecutive samples every [stepMs] over the clip's source range. */
    fun motionProfile(context: Context, clip: Clip, stepMs: Long = 500, progress: (Float) -> Unit = {}): FloatArray {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(context, Uri.parse(clip.uri))
            val n = ((clip.endMs - clip.startMs) / stepMs).toInt().coerceAtLeast(1)
            val out = FloatArray(n)
            var prev: FloatArray? = null
            for (i in 0 until n) {
                val t = clip.startMs + i * stepMs
                val bmp = r.getScaledFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST, 64, 36)
                if (bmp != null) {
                    val h = histogram(bmp)
                    bmp.recycle()
                    prev?.let { p -> out[i] = h.indices.sumOf { abs(h[it] - p[it]).toDouble() }.toFloat() / 2f * 3f }
                    prev = h
                }
                progress((i + 1f) / n)
            }
            return out
        } catch (e: Exception) {
            return FloatArray(1)
        } finally {
            r.release()
        }
    }

    /** Scene cut points (source ms) inside the clip. */
    fun sceneCuts(context: Context, clip: Clip, progress: (Float) -> Unit = {}): List<Long> {
        val step = 400L
        val m = motionProfile(context, clip, step, progress)
        if (m.size < 3) return emptyList()
        val sorted = m.sorted()
        val median = sorted[sorted.size / 2]
        val thr = max(0.35f, median * 4f)
        val cuts = mutableListOf<Long>()
        var last = clip.startMs
        for (i in 1 until m.size) {
            val isPeak = m[i] >= thr && m[i] >= m[i - 1] && (i + 1 >= m.size || m[i] >= m[i + 1])
            val t = clip.startMs + i * step
            if (isPeak && t - last >= 1200 && clip.endMs - t >= 1000) { cuts += t; last = t }
        }
        return cuts
    }

    /**
     * Picks the most "interesting" moments (loud + visually active) across all clips,
     * returning (clipIndex, start, end) in source ms, in chronological order.
     */
    fun highlights(context: Context, clips: List<Clip>, targetMs: Long, progress: (Float) -> Unit = {}): List<Triple<Int, Long, Long>> {
        val win = 1000L
        data class W(val clip: Int, val start: Long, var score: Float)
        val windows = mutableListOf<W>()
        clips.forEachIndexed { ci, clip ->
            val base = ci.toFloat() / clips.size
            val span = 1f / clips.size
            val audio = audioLevels(context, Uri.parse(clip.uri), clip.startMs, clip.endMs, win) { progress(base + it * span * 0.5f) }
            val motion = motionProfile(context, clip, win) { progress(base + span * 0.5f + it * span * 0.5f) }
            val n = ((clip.endMs - clip.startMs) / win).toInt()
            val aMax = audio?.maxOrNull()?.takeIf { it > 0 } ?: 1f
            val mMax = motion.maxOrNull()?.takeIf { it > 0 } ?: 1f
            for (i in 0 until n) {
                val a = (audio?.getOrNull(i) ?: 0f) / aMax
                val mo = (motion.getOrNull(i) ?: 0f) / mMax
                windows += W(ci, clip.startMs + i * win, a * 0.6f + mo * 0.4f)
            }
        }
        if (windows.isEmpty()) return emptyList()
        // smooth so we prefer contiguous moments
        val smoothed = windows.mapIndexed { i, w ->
            val nb = listOfNotNull(windows.getOrNull(i - 1)?.takeIf { it.clip == w.clip }, windows.getOrNull(i + 1)?.takeIf { it.clip == w.clip })
            w.score * 0.6f + nb.map { it.score }.average().toFloat().let { if (it.isNaN()) 0f else it } * 0.4f
        }
        val need = (targetMs / win).toInt().coerceAtLeast(2)
        val chosen = smoothed.indices.sortedByDescending { smoothed[it] }.take(need).toSortedSet()
        // grow isolated windows into at least 2s segments
        val withNeighbours = chosen.toMutableSet()
        for (i in chosen) {
            val hasNb = (i - 1 in chosen && windows[i - 1].clip == windows[i].clip) || (i + 1 in chosen && windows.getOrNull(i + 1)?.clip == windows[i].clip)
            if (!hasNb && windows.getOrNull(i + 1)?.clip == windows[i].clip) withNeighbours += i + 1
        }
        val result = mutableListOf<Triple<Int, Long, Long>>()
        for (i in withNeighbours.sorted()) {
            val w = windows[i]
            val last = result.lastOrNull()
            if (last != null && last.first == w.clip && last.third == w.start) {
                result[result.size - 1] = Triple(last.first, last.second, w.start + win)
            } else result += Triple(w.clip, w.start, w.start + win)
        }
        return result.map { (c, s, e) -> Triple(c, s, min(e, clips[c].endMs)) }
    }
}
