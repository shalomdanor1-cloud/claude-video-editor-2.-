package com.claude.videoeditor.ai

import com.claude.videoeditor.model.AudioItem
import com.claude.videoeditor.model.Clip
import com.claude.videoeditor.model.Overlay
import com.claude.videoeditor.model.Project
import com.claude.videoeditor.model.TextItem
import com.claude.videoeditor.model.newId

/** Pure, side-effect free project transformations (used by UI, voice commands and Claude tools). */
object ProjectOps {

    const val MIN_CLIP_MS = 100L

    /** Index of the clip under output time [t] (last clip if t >= total). -1 when empty. */
    fun clipIndexAt(p: Project, t: Long): Int {
        if (p.clips.isEmpty()) return -1
        var acc = 0L
        for ((i, c) in p.clips.withIndex()) {
            if (t < acc + c.durationMs) return i
            acc += c.durationMs
        }
        return p.clips.lastIndex
    }

    /** Output time -> source time inside clip [i]. */
    fun sourceAt(p: Project, i: Int, t: Long): Long {
        val c = p.clips[i]
        return (c.startMs + ((t - p.offsetOf(i)).coerceAtLeast(0) * c.speed).toLong()).coerceIn(c.startMs, c.endMs)
    }

    /** Splits the clip under output time [t]. Returns null if [t] is too close to a clip edge. */
    fun splitAt(p: Project, t: Long): Project? {
        val i = clipIndexAt(p, t)
        if (i < 0) return null
        return splitClip(p, i, sourceAt(p, i, t))
    }

    fun splitClip(p: Project, i: Int, atSourceMs: Long): Project? {
        val c = p.clips.getOrNull(i) ?: return null
        if (atSourceMs <= c.startMs + MIN_CLIP_MS || atSourceMs >= c.endMs - MIN_CLIP_MS) return null
        return p.copy(clips = p.clips.toMutableList().also {
            it[i] = c.copy(endMs = atSourceMs, audioFadeOutMs = 0)
            it.add(i + 1, c.copy(id = newId(), startMs = atSourceMs, transitionIn = "none", audioFadeInMs = 0))
        })
    }

    fun moveClip(p: Project, from: Int, to: Int): Project {
        if (from !in p.clips.indices) return p
        val t = to.coerceIn(0, p.clips.lastIndex)
        if (t == from) return p
        return p.copy(clips = p.clips.toMutableList().also { val c = it.removeAt(from); it.add(t, c) })
    }

    fun deleteClip(p: Project, i: Int): Project =
        if (i in p.clips.indices) p.copy(clips = p.clips.toMutableList().also { it.removeAt(i) }) else p

    fun duplicateClip(p: Project, i: Int): Project =
        if (i in p.clips.indices) p.copy(clips = p.clips.toMutableList().also { it.add(i + 1, it[i].copy(id = newId())) }) else p

    fun updateClip(p: Project, id: String, f: (Clip) -> Clip): Project =
        p.copy(clips = p.clips.map { if (it.id == id) f(it) else it })

    /** Time remapping for a ripple delete of [s, e). */
    private fun remap(x: Long, s: Long, e: Long): Long = when {
        x <= s -> x
        x < e -> s
        else -> x - (e - s)
    }

    /**
     * Removes the OUTPUT range [s, e) from the video (splitting clips as needed) and shifts every timed item
     * (texts, captions, overlays, audio starts) so they stay aligned with the picture.
     */
    fun rippleDelete(p: Project, s0: Long, e0: Long): Project {
        val s = s0.coerceAtLeast(0); val e = e0.coerceAtMost(p.totalMs)
        if (e - s < 20) return p
        val out = mutableListOf<Clip>()
        var acc = 0L
        for (c in p.clips) {
            val o = acc; val d = c.durationMs
            acc += d
            if (e <= o || s >= o + d) { out += c; continue }
            fun src(x: Long) = (c.startMs + ((x - o) * c.speed).toLong()).coerceIn(c.startMs, c.endMs)
            if (s > o) {
                val endSrc = src(s)
                if (endSrc - c.startMs >= MIN_CLIP_MS) out += c.copy(endMs = endSrc, audioFadeOutMs = 0)
            }
            if (e < o + d) {
                val startSrc = src(e)
                if (c.endMs - startSrc >= MIN_CLIP_MS) out += c.copy(id = if (s > o) newId() else c.id, startMs = startSrc,
                    transitionIn = if (s > o) "none" else c.transitionIn, audioFadeInMs = 0)
            }
        }
        val texts = p.texts.mapNotNull { t ->
            val a = remap(t.startMs, s, e); val b = remap(t.endMs, s, e)
            if (b - a < 150) null else t.copy(startMs = a, endMs = b)
        }
        val overlays = p.overlays.mapNotNull { o ->
            val a = remap(o.startMs, s, e); val b = remap(o.endMs, s, e)
            if (b - a < 150) null else o.copy(startMs = a, endMs = b,
                sourceStartMs = if (o.startMs in s until e) o.sourceStartMs + (e - o.startMs) else o.sourceStartMs)
        }
        val audios = p.audios.map { a -> if (a.startMs >= e) a.copy(startMs = a.startMs - (e - s)) else a }
        return p.copy(clips = out, texts = texts, overlays = overlays, audios = audios)
    }

    /** Keeps only [kept] source ranges of clip [clipId] using ripple deletes (so captions stay aligned). */
    fun keepSourceRanges(p: Project, clipId: String, kept: List<Pair<Long, Long>>): Project {
        val i = p.clips.indexOfFirst { it.id == clipId }
        if (i < 0 || kept.isEmpty()) return p
        val c = p.clips[i]
        val sorted = kept.sortedBy { it.first }
        val removed = mutableListOf<Pair<Long, Long>>()
        var cur = c.startMs
        for ((a, b) in sorted) {
            if (a > cur) removed += cur to a
            cur = maxOf(cur, b)
        }
        if (cur < c.endMs) removed += cur to c.endMs
        var np = p
        // delete from the end so earlier output times stay valid
        for ((a, b) in removed.sortedByDescending { it.first }) {
            val ci = np.clips.indexOfFirst { it.id == clipId }.takeIf { it >= 0 } ?: break
            val os = np.sourceToOutput(ci, a.coerceIn(np.clips[ci].startMs, np.clips[ci].endMs)) ?: continue
            val oe = np.sourceToOutput(ci, b.coerceIn(np.clips[ci].startMs, np.clips[ci].endMs)) ?: continue
            // the clip may have been split already: find the piece containing a
            np = rippleDelete(np, os, oe)
        }
        return np
    }

    fun upsertText(p: Project, t: TextItem): Project =
        if (p.texts.any { it.id == t.id }) p.copy(texts = p.texts.map { if (it.id == t.id) t else it }) else p.copy(texts = p.texts + t)

    fun upsertOverlay(p: Project, o: Overlay): Project =
        if (p.overlays.any { it.id == o.id }) p.copy(overlays = p.overlays.map { if (it.id == o.id) o else it }) else p.copy(overlays = p.overlays + o)

    fun upsertAudio(p: Project, a: AudioItem): Project =
        if (p.audios.any { it.id == a.id }) p.copy(audios = p.audios.map { if (it.id == a.id) a else it }) else p.copy(audios = p.audios + a)

    /**
     * Beat sync: trims every clip so that its end lands on a beat (output timeline), taking the beat
     * nearest to (but not after) its current end and at least [minMs] after its start.
     * Clips that are long relative to the beat grid are additionally cut every [beatsPerCut] beats.
     */
    fun beatSync(p: Project, beatsOut: List<Long>, beatsPerCut: Int = 0, minMs: Long = 350): Project {
        if (beatsOut.size < 2 || p.clips.isEmpty()) return p
        val beats = beatsOut.sorted()
        val result = mutableListOf<Clip>()
        var t = 0L
        for (c0 in p.clips) {
            var c = c0
            // optional: chop long clips into beat-length pieces
            while (true) {
                val idealEnd = t + c.durationMs
                val candidates = beats.filter { it >= t + minMs && it <= idealEnd }
                if (candidates.isEmpty()) {
                    result += c; t += c.durationMs; break
                }
                val endOut = if (beatsPerCut > 0) {
                    val after = beats.filter { it > t + minMs }
                    after.getOrNull(beatsPerCut - 1)?.takeIf { it <= idealEnd } ?: candidates.last()
                } else candidates.last()
                val srcEnd = (c.startMs + ((endOut - t) * c.speed).toLong()).coerceIn(c.startMs + MIN_CLIP_MS, c.endMs)
                val piece = c.copy(endMs = srcEnd)
                result += piece
                t += piece.durationMs
                if (beatsPerCut <= 0 || c.endMs - srcEnd < 600) break
                c = c.copy(id = newId(), startMs = srcEnd, transitionIn = "none")
            }
        }
        return p.copy(clips = result)
    }

    /** Center-crop fractions so the clip shows the given aspect ratio. */
    fun cropForAspect(c: Clip, ratio: Float?): Clip {
        if (ratio == null) return c.copy(cropL = 0f, cropR = 0f, cropT = 0f, cropB = 0f)
        var w = c.width.toFloat(); var h = c.height.toFloat()
        if (c.rotation == 90 || c.rotation == 270) { val t = w; w = h; h = t }
        if (w <= 0 || h <= 0) return c
        val cur = w / h
        return if (cur > ratio) {
            val keep = ratio / cur
            val side = ((1 - keep) / 2).coerceIn(0f, 0.49f)
            c.copy(cropL = side, cropR = side, cropT = 0f, cropB = 0f)
        } else {
            val keep = cur / ratio
            val side = ((1 - keep) / 2).coerceIn(0f, 0.49f)
            c.copy(cropT = side, cropB = side, cropL = 0f, cropR = 0f)
        }
    }

    fun parseColor(s: String?, def: Int = 0xFFFFFFFF.toInt()): Int {
        if (s.isNullOrBlank()) return def
        val named = mapOf("white" to 0xFFFFFFFF, "black" to 0xFF000000, "yellow" to 0xFFFFD60A, "red" to 0xFFFF453A,
            "blue" to 0xFF0A84FF, "green" to 0xFF30D158, "orange" to 0xFFFF9F0A, "pink" to 0xFFFF375F, "purple" to 0xFFBF5AF2)
        named[s.lowercase()]?.let { return it.toInt() }
        return try {
            val hex = s.removePrefix("#")
            val v = hex.toLong(16)
            if (hex.length <= 6) (0xFF000000 or v).toInt() else v.toInt()
        } catch (e: Exception) { def }
    }

    fun colorHex(c: Int) = "#%06X".format(c and 0xFFFFFF)
}
