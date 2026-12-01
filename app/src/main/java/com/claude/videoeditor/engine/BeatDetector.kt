package com.claude.videoeditor.engine

import android.content.Context
import android.net.Uri
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * CONTRACT (engine owner implements): beat timestamps (ms, source time of the audio file) for beat-synced cutting.
 * Call off main thread. Empty list on failure.
 *
 * Algorithm: mono audio is decimated to ~11 kHz, a log-magnitude spectral-flux onset envelope is computed
 * (1024-point FFT, ~11.6 ms hop), the tempo is estimated by a prior-weighted autocorrelation of the envelope
 * (60..190 BPM, preferring ~120) and beats are tracked with dynamic programming (Ellis 2007), so beats stay
 * on a steady grid but snap to real onsets.
 */
object BeatDetector {

    /** Result of [analyze]: beats (ms) plus estimated tempo and per-beat onset strength (0..1). */
    data class Analysis(val beatsMs: List<Long>, val bpm: Float, val strengths: List<Float>)

    fun beats(context: Context, uri: String, onProgress: (Float) -> Unit = {}): List<Long> =
        analyze(context, uri, onProgress)?.beatsMs ?: emptyList()

    /** Like [beats] but also returns tempo and beat strengths (strong beats are good cut points). */
    fun analyze(context: Context, uri: String, onProgress: (Float) -> Unit = {}): Analysis? {
        try {
            // ---- 1. decode + decimate to ~11 kHz mono
            val target = 11025
            var buf = FloatArray(1 shl 20)
            var n = 0
            var rate = 0
            var acc = 0f; var accN = 0; var step = 1
            PcmDecoder.decode(context, Uri.parse(uri), 0, 0, { onProgress(it * 0.6f) }) { s, cnt, _, sr ->
                if (rate == 0) { rate = sr; step = max(1, (sr.toFloat() / target).roundToInt()) }
                for (i in 0 until cnt) {
                    acc += s[i]; accN++
                    if (accN == step) {
                        if (n >= buf.size) buf = buf.copyOf(buf.size * 2)
                        buf[n++] = acc / step
                        acc = 0f; accN = 0
                    }
                }
                n < 11025 * 60 * 30 // cap at 30 minutes
            } ?: return null
            if (n < 2048 || rate == 0) return null
            val sr = rate.toFloat() / step

            // ---- 2. onset envelope (spectral flux on log magnitude)
            val fftN = 1024
            val hop = 128
            val frames = (n - fftN) / hop + 1
            if (frames < 16) return null
            val window = FloatArray(fftN) { (0.5 - 0.5 * cos(2 * PI * it / fftN)).toFloat() }
            val re = FloatArray(fftN); val im = FloatArray(fftN)
            val bins = fftN / 2
            var prevMag = FloatArray(bins)
            var curMag = FloatArray(bins)
            val onset = FloatArray(frames)
            val maxBin = min(bins, (5000f / sr * fftN).toInt()) // ignore >5 kHz hiss
            for (f in 0 until frames) {
                val off = f * hop
                for (i in 0 until fftN) { re[i] = buf[off + i] * window[i]; im[i] = 0f }
                fft(re, im)
                var flux = 0f
                for (k in 1 until maxBin) {
                    val m = ln(1f + 100f * sqrt(re[k] * re[k] + im[k] * im[k]))
                    curMag[k] = m
                    val d = m - prevMag[k]
                    if (d > 0) flux += d
                }
                onset[f] = flux
                val t = prevMag; prevMag = curMag; curMag = t
                if (f % 512 == 0) onProgress(0.6f + 0.3f * f / frames)
            }
            // high-pass the envelope (remove slow loudness changes) and normalise
            val fps = sr / hop
            val smoothW = max(1, (fps * 0.4f).toInt())
            val env = FloatArray(frames)
            var run = 0f
            for (i in 0 until frames) {
                run += onset[i]
                if (i >= smoothW) run -= onset[i - smoothW]
                val mean = run / min(i + 1, smoothW)
                env[i] = max(0f, onset[i] - mean)
            }
            val sd = sqrt(env.fold(0.0) { a, v -> a + v * v } / frames).toFloat().coerceAtLeast(1e-6f)
            for (i in env.indices) env[i] /= sd

            // ---- 3. tempo by autocorrelation with a log-gaussian prior around 120 BPM
            val minLag = (fps * 60f / 190f).toInt().coerceAtLeast(1)
            val maxLag = (fps * 60f / 60f).toInt().coerceAtMost(frames / 2)
            if (maxLag <= minLag) return null
            val limit = min(frames, (fps * 90).toInt()) // first 90 s are enough for tempo
            var bestLag = minLag; var bestScore = -1.0
            val lagScores = DoubleArray(maxLag + 1)
            for (lag in minLag..maxLag) {
                var s = 0.0
                for (i in lag until limit) s += env[i] * env[i - lag]
                s /= (limit - lag)
                val bpm = 60f * fps / lag
                val w = exp(-0.5 * (ln(bpm / 120.0) / ln(2.0) / 0.9).let { it * it })
                lagScores[lag] = s * w
                if (lagScores[lag] > bestScore) { bestScore = lagScores[lag]; bestLag = lag }
            }
            // refine with parabolic interpolation
            var period = bestLag.toFloat()
            if (bestLag in (minLag + 1) until maxLag) {
                val a = lagScores[bestLag - 1]; val b = lagScores[bestLag]; val c = lagScores[bestLag + 1]
                val denom = a - 2 * b + c
                if (denom != 0.0) period += (0.5 * (a - c) / denom).toFloat().coerceIn(-0.5f, 0.5f)
            }
            val bpm = 60f * fps / period

            // ---- 4. dynamic-programming beat tracking
            val tightness = 100f
            val score = FloatArray(frames)
            val backlink = IntArray(frames) { -1 }
            val pMin = (period * 0.5f).toInt().coerceAtLeast(1)
            val pMax = (period * 2f).toInt()
            for (i in 0 until frames) {
                var best = 0f; var bestJ = -1
                val jFrom = i - pMax; val jTo = i - pMin
                for (j in max(0, jFrom)..jTo) {
                    if (j < 0) continue
                    val d = ln((i - j) / period)
                    val v = score[j] - tightness * d * d
                    if (bestJ < 0 || v > best) { best = v; bestJ = j }
                }
                score[i] = env[i] + if (bestJ >= 0) max(0f, best) else 0f
                backlink[i] = if (bestJ >= 0 && best > 0f) bestJ else -1
            }
            // pick the best end point in the last period
            var end = frames - 1
            var bestEnd = Float.NEGATIVE_INFINITY
            for (i in max(0, frames - period.toInt() * 2) until frames) if (score[i] > bestEnd) { bestEnd = score[i]; end = i }
            val idx = ArrayList<Int>()
            var cur = end
            while (cur >= 0) { idx += cur; cur = backlink[cur] }
            idx.reverse()
            onProgress(1f)
            // frame index -> ms (centre of the analysis window)
            val envMax = env.maxOrNull()?.coerceAtLeast(1e-6f) ?: 1f
            val beats = idx.map { (((it * hop + fftN / 2) / sr) * 1000f).toLong() }
            val strengths = idx.map { (env[it] / envMax).coerceIn(0f, 1f) }
            return Analysis(beats, bpm, strengths)
        } catch (e: Exception) {
            return null
        }
    }

    /** In-place iterative radix-2 FFT. */
    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j xor bit
            if (i < j) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang).toFloat(); val wi = sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var cr = 1f; var ci = 0f
                val half = len / 2
                for (k in 0 until half) {
                    val a = i + k; val b = a + half
                    val xr = re[b] * cr - im[b] * ci
                    val xi = re[b] * ci + im[b] * cr
                    re[b] = re[a] - xr; im[b] = im[a] - xi
                    re[a] += xr; im[a] += xi
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr; cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
