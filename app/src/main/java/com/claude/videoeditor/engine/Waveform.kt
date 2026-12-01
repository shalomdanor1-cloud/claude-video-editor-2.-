package com.claude.videoeditor.engine

import android.content.Context
import android.net.Uri
import android.util.LruCache
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * CONTRACT (engine owner implements): audio peaks for drawing waveforms in the timeline.
 * Returns [buckets] values 0..1 covering source range [startMs, endMs). Empty array if no audio. Call off main thread.
 * Implementation should cache results per (uri,start,end,buckets).
 *
 * Implementation: the audio is decoded once into a 10 ms peak "envelope" which is cached in memory and on disk
 * (cacheDir/waveforms). Any later request for a sub-range / bucket count is derived from the envelope in microseconds,
 * so zooming the timeline never decodes again.
 */
object Waveform {
    private const val RES_MS = 10L

    private class Envelope(val startMs: Long, val endMs: Long, val peaks: FloatArray)

    private val envelopes = LruCache<String, MutableList<Envelope>>(24)
    private val results = LruCache<String, FloatArray>(256)
    private val noAudio = HashSet<String>()
    private val locks = HashMap<String, Any>()

    private fun lockFor(uri: String): Any = synchronized(locks) { locks.getOrPut(uri) { Any() } }

    fun peaks(context: Context, uri: String, startMs: Long, endMs: Long, buckets: Int): FloatArray {
        if (buckets <= 0 || endMs <= startMs) return FloatArray(0)
        val key = "$uri|$startMs|$endMs|$buckets"
        results.get(key)?.let { return it }
        synchronized(noAudio) { if (uri in noAudio) return FloatArray(0) }
        val env = synchronized(lockFor(uri)) { envelopeFor(context, uri, startMs, endMs) } ?: return FloatArray(0)
        val out = FloatArray(buckets)
        val span = (endMs - startMs).toDouble()
        var maxV = 0f
        for (b in 0 until buckets) {
            val a = startMs + (span * b / buckets).toLong()
            val e = startMs + (span * (b + 1) / buckets).toLong()
            var i0 = ((a - env.startMs) / RES_MS).toInt()
            var i1 = ((e - env.startMs + RES_MS - 1) / RES_MS).toInt()
            i0 = i0.coerceIn(0, env.peaks.size); i1 = i1.coerceIn(i0, env.peaks.size)
            var m = 0f
            if (i1 == i0 && i0 < env.peaks.size) m = env.peaks[i0]
            for (i in i0 until i1) if (env.peaks[i] > m) m = env.peaks[i]
            out[b] = m
            if (m > maxV) maxV = m
        }
        // normalise so loud material reaches the top, without inflating near-silence more than 4x
        val norm = 1f / max(maxV, 0.25f)
        for (b in 0 until buckets) out[b] = min(1f, out[b] * norm)
        results.put(key, out)
        return out
    }

    /** Clears memory caches (disk cache is kept). */
    fun clearMemory() { envelopes.evictAll(); results.evictAll() }

    private fun envelopeFor(context: Context, uri: String, startMs: Long, endMs: Long): Envelope? {
        envelopes.get(uri)?.firstOrNull { it.startMs <= startMs && it.endMs >= endMs }?.let { return it }
        // disk cache: whole-file envelope
        val file = diskFile(context, uri)
        readDisk(file)?.let { e ->
            if (e.startMs <= startMs && e.endMs >= endMs) { remember(uri, e); return e }
        }
        // decode: prefer the whole file when it is not very long (so other clips of the same file are free)
        val dur = probeDurationMs(context, uri)
        val whole = dur in 1..20 * 60_000L
        val a = if (whole) 0L else startMs
        val b = if (whole) dur else endMs
        val env = decodeEnvelope(context, uri, a, b) ?: run {
            synchronized(noAudio) { noAudio += uri }
            return null
        }
        remember(uri, env)
        if (whole) writeDisk(file, env)
        return env
    }

    private fun remember(uri: String, e: Envelope) {
        val list = envelopes.get(uri) ?: mutableListOf<Envelope>().also { envelopes.put(uri, it) }
        list += e
        if (list.size > 6) list.removeAt(0)
    }

    private fun probeDurationMs(context: Context, uri: String): Long = try {
        val r = android.media.MediaMetadataRetriever()
        r.setDataSource(context, Uri.parse(uri))
        val d = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        r.release(); d
    } catch (_: Exception) { 0L }

    private fun decodeEnvelope(context: Context, uri: String, startMs: Long, endMs: Long): Envelope? {
        val n = ((endMs - startMs) / RES_MS + 1).toInt().coerceAtLeast(1)
        val peaks = FloatArray(n)
        val startUs = startMs * 1000
        PcmDecoder.decode(context, Uri.parse(uri), startMs, endMs) { s, cnt, t0, sr ->
            val perWin = (sr * RES_MS / 1000).toInt().coerceAtLeast(1)
            var w = ((t0 - startUs) * sr / 1_000_000L / perWin).toInt()
            // phase inside the first window
            var inWin = (((t0 - startUs) * sr / 1_000_000L) % perWin).toInt()
            var i = 0
            while (i < cnt) {
                if (w >= n) return@decode false
                val take = min(cnt - i, perWin - inWin)
                if (w >= 0) {
                    var m = peaks[w]
                    for (k in i until i + take) { val v = abs(s[k]); if (v > m) m = v }
                    peaks[w] = m
                }
                i += take; inWin += take
                if (inWin >= perWin) { inWin = 0; w++ }
            }
            true
        } ?: return null
        return Envelope(startMs, endMs, peaks)
    }

    private fun diskFile(context: Context, uri: String): File {
        val dir = File(context.cacheDir, "waveforms").apply { mkdirs() }
        return File(dir, "w_" + Integer.toHexString(uri.hashCode()) + "_" + uri.length + ".bin")
    }

    private fun readDisk(f: File): Envelope? = try {
        if (!f.exists()) null else DataInputStream(f.inputStream().buffered()).use { inp ->
            val s = inp.readLong(); val e = inp.readLong(); val n = inp.readInt()
            val p = FloatArray(n)
            for (i in 0 until n) p[i] = (inp.readUnsignedByte()) / 255f
            Envelope(s, e, p)
        }
    } catch (_: Exception) { null }

    private fun writeDisk(f: File, e: Envelope) {
        try {
            DataOutputStream(f.outputStream().buffered()).use { o ->
                o.writeLong(e.startMs); o.writeLong(e.endMs); o.writeInt(e.peaks.size)
                for (v in e.peaks) o.writeByte((v.coerceIn(0f, 1f) * 255f).toInt())
            }
        } catch (_: Exception) {}
    }
}
