@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.claude.videoeditor.engine

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh

/**
 * Gain automation over an item's OUTPUT time (µs from the item start): volume, fades, ducking,
 * plus optional speech clean-up (80 Hz high-pass + smooth downward expander / noise gate).
 * Supports 16-bit and float PCM; gains > 1 are soft-limited instead of clipping.
 */
internal class GainEnvelopeProcessor(
    private val gainAt: (Long) -> Float,
    private val denoise: Boolean = false,
) : BaseAudioProcessor() {

    private var frames = 0L
    // denoise state per channel
    private var hpX = FloatArray(0); private var hpY = FloatArray(0)
    private var env = FloatArray(0); private var gate = FloatArray(0)
    private var hpA = 0f
    private var attack = 0f; private var release = 0f; private var gateAtt = 0f; private var gateRel = 0f
    private var noiseFloor = 0.004f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        val ch = inputAudioFormat.channelCount
        val sr = inputAudioFormat.sampleRate.toFloat()
        hpX = FloatArray(ch); hpY = FloatArray(ch); env = FloatArray(ch); gate = FloatArray(ch) { 1f }
        val rc = 1f / (2f * Math.PI.toFloat() * 80f)
        hpA = rc / (rc + 1f / sr)
        attack = 1f - exp(-1f / (0.005f * sr)); release = 1f - exp(-1f / (0.12f * sr))
        gateAtt = 1f - exp(-1f / (0.01f * sr)); gateRel = 1f - exp(-1f / (0.15f * sr))
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val fmt = inputAudioFormat
        val remaining = inputBuffer.remaining()
        if (remaining == 0) return
        val out = replaceOutputBuffer(remaining)
        val ch = fmt.channelCount
        val sr = fmt.sampleRate
        val isFloat = fmt.encoding == C.ENCODING_PCM_FLOAT
        val bpf = fmt.bytesPerFrame
        val n = remaining / bpf
        var gainFrame = -1L
        var g = 1f; var gNext = 1f
        val step = max(1, sr / 200) // evaluate the envelope every 5 ms, interpolate between
        for (f in 0 until n) {
            val abs = frames + f
            if (gainFrame < 0 || abs >= gainFrame + step) {
                gainFrame = abs - (abs % step)
                g = gainAt(gainFrame * 1_000_000L / sr)
                gNext = gainAt((gainFrame + step) * 1_000_000L / sr)
            }
            val k = g + (gNext - g) * ((abs - gainFrame).toFloat() / step)
            for (c in 0 until ch) {
                var s = if (isFloat) inputBuffer.getFloat() else inputBuffer.getShort() / 32768f
                if (denoise) s = clean(c, s)
                s *= k
                if (s > 0.89f || s < -0.89f) s = softClip(s)
                if (isFloat) out.putFloat(s) else out.putShort((s.coerceIn(-1f, 1f) * 32767f).toInt().toShort())
            }
        }
        frames += n
        out.flip()
    }

    private fun clean(c: Int, x: Float): Float {
        // one-pole high-pass (rumble / handling noise)
        val y = hpA * (hpY[c] + x - hpX[c])
        hpX[c] = x; hpY[c] = y
        // envelope follower + downward expander below an adaptive noise floor
        val a = abs(y)
        env[c] += (a - env[c]) * (if (a > env[c]) attack else release)
        // adapt noise floor slowly towards quiet passages
        if (env[c] < noiseFloor * 2f) noiseFloor += (env[c] - noiseFloor) * 0.00002f
        noiseFloor = noiseFloor.coerceIn(0.0008f, 0.03f)
        val thr = noiseFloor * 3f
        val target = if (env[c] >= thr) 1f else max(0.12f, (env[c] / thr).let { it * it })
        gate[c] += (target - gate[c]) * (if (target > gate[c]) gateAtt else gateRel)
        return y * gate[c]
    }

    private fun softClip(s: Float): Float {
        val sign = if (s < 0) -1f else 1f
        val a = abs(s)
        return sign * (0.89f + 0.11f * tanh((a - 0.89f) / 0.11f))
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        frames = if (inputAudioFormat.sampleRate > 0) streamMetadata.positionOffsetUs * inputAudioFormat.sampleRate / 1_000_000L else 0L
        hpX.fill(0f); hpY.fill(0f); env.fill(0f); gate.fill(1f)
    }

    override fun onReset() { frames = 0 }
}

/** Piecewise gain envelope helpers (all times in µs). */
internal object Envelope {
    /** Linear fade-in over [inUs] and fade-out over [outUs] for an item lasting [durUs]. */
    fun fades(t: Long, durUs: Long, inUs: Long, outUs: Long): Float {
        var g = 1f
        if (inUs > 0 && t < inUs) g = min(g, t.toFloat() / inUs)
        if (outUs > 0 && durUs > 0 && t > durUs - outUs) g = min(g, (durUs - t).toFloat() / outUs)
        return g.coerceIn(0f, 1f)
    }

    /**
     * Ducking factor at output time [t]: 1 outside [regions], [level] inside, with [rampUs] ramps.
     * Regions must be sorted and non-overlapping.
     */
    fun duck(t: Long, regions: List<LongArray>, level: Float, rampUs: Long = 250_000): Float {
        if (regions.isEmpty()) return 1f
        var lo = 0; var hi = regions.size - 1
        // nearest region by binary search on start
        while (lo < hi) { val mid = (lo + hi + 1) / 2; if (regions[mid][0] <= t) lo = mid else hi = mid - 1 }
        var best = 1f
        for (i in max(0, lo - 1)..min(regions.size - 1, lo + 1)) {
            val a = regions[i][0]; val b = regions[i][1]
            val d = when {
                t < a - rampUs || t > b + rampUs -> 1f
                t < a -> 1f - (1f - level) * ((t - (a - rampUs)).toFloat() / rampUs)
                t > b -> level + (1f - level) * ((t - b).toFloat() / rampUs)
                else -> level
            }
            best = min(best, d)
        }
        return best
    }

    /** Merges overlapping/close ranges (gap < [joinUs]). */
    fun merge(ranges: List<LongArray>, joinUs: Long = 400_000): List<LongArray> {
        val s = ranges.filter { it[1] > it[0] }.sortedBy { it[0] }
        val out = ArrayList<LongArray>()
        for (r in s) {
            val last = out.lastOrNull()
            if (last != null && r[0] <= last[1] + joinUs) last[1] = max(last[1], r[1]) else out += longArrayOf(r[0], r[1])
        }
        return out
    }
}
