package com.claude.videoeditor.ui

import android.graphics.Bitmap
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.splineBasedDecay
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.claude.videoeditor.EditorViewModel
import com.claude.videoeditor.SelKind
import com.claude.videoeditor.Selection
import com.claude.videoeditor.media.Thumbs
import com.claude.videoeditor.model.AudioItem
import com.claude.videoeditor.model.Clip
import com.claude.videoeditor.model.Project
import com.claude.videoeditor.model.formatMs
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

private data class ClipTrim(val id: String, val start: Long, val end: Long, val left: Boolean)
private data class ItemDraft(val id: String, val start: Long, val end: Long)
private data class Reorder(val id: String, val from: Int, val fingerX: Float)
private enum class Edge { MOVE, LEFT, RIGHT }

private class LaneEntry(
    val id: String, val kind: SelKind, val start: Long, val end: Long, val label: String, val color: Color,
    val minStart: Long = 0, val maxEnd: Long = Long.MAX_VALUE, val minLeftStart: Long = 0, val audio: AudioItem? = null,
)

/**
 * CapCut-style multi-track timeline: fixed center playhead, horizontal scrub, pinch zoom,
 * thumbnail filmstrips, trim handles, long-press reorder, transition buttons and item lanes.
 */
@Composable
fun Timeline(vm: EditorViewModel, project: Project, selection: Selection?, modifier: Modifier = Modifier, onAddMedia: () -> Unit, onQuickAdd: (String) -> Unit) {
    val pp = vm.player
    val density = LocalDensity.current
    val haptic = LocalHapticFeedback.current
    val touchSlop = LocalViewConfiguration.current.touchSlop
    val scope = rememberCoroutineScope()
    var z by remember { mutableFloatStateOf(with(density) { 64.dp.toPx() } / 1000f) } // px per ms
    var clipTrim by remember { mutableStateOf<ClipTrim?>(null) }
    var itemDraft by remember { mutableStateOf<ItemDraft?>(null) }
    var reorder by remember { mutableStateOf<Reorder?>(null) }
    var flingJob by remember { mutableStateOf<Job?>(null) }
    val proj by rememberUpdatedState(project)
    var lastSnap by remember { mutableStateOf<Long?>(null) }
    val snapPx = with(density) { 10.dp.toPx() }

    // keep total content width below Compose's max constraint size
    val maxZ = (200_000f / project.totalMs.coerceAtLeast(1)).coerceAtMost(1.6f)
    LaunchedEffect(maxZ) { if (z > maxZ) z = maxZ }
    val trackH = 58.dp
    val laneH = 26.dp

    fun snapCandidates(excludeId: String?): List<Long> {
        val p = proj
        val out = ArrayList<Long>()
        out += pp.timeMs
        var acc = 0L
        out += 0L
        p.clips.forEach { acc += it.durationMs; out += acc }
        p.texts.forEach { if (it.id != excludeId) { out += it.startMs; out += it.endMs } }
        p.overlays.forEach { if (it.id != excludeId) { out += it.startMs; out += it.endMs } }
        p.audios.forEach { if (it.id != excludeId) out += it.startMs }
        return out
    }

    /** Returns the snapped time (or null) for an edge at [t]. */
    fun snap(t: Long, excludeId: String?): Long? {
        val c = snapCandidates(excludeId).minByOrNull { abs(it - t) } ?: return null
        val hit = if (abs(c - t) * z <= snapPx) c else null
        if (hit != null && hit != lastSnap) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        lastSnap = hit
        return hit
    }

    Ltr {
        BoxWithConstraints(
            modifier.background(C.Bg).clipToBounds()
                .pointerInput(Unit) {
                    val decay = splineBasedDecay<Float>(this)
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        flingJob?.cancel()
                        val vt = VelocityTracker()
                        vt.addPosition(down.uptimeMillis, down.position)
                        var tx = 0f; var ty = 0f
                        var scrolling = false; var zooming = false; var aborted = false
                        do {
                            val ev = awaitPointerEvent()
                            if (!scrolling && !zooming && ev.changes.any { it.isConsumed }) { aborted = true; break }
                            val pressed = ev.changes.count { it.pressed }
                            if (pressed >= 2) {
                                if (!zooming) { zooming = true; if (scrolling) { pp.endScrub(); scrolling = false } }
                                val zf = ev.calculateZoom()
                                val minZ = (size.width * 0.6f / proj.totalMs.coerceAtLeast(1000)).coerceAtMost(0.01f)
                                z = (z * zf).coerceIn(minZ, (200_000f / proj.totalMs.coerceAtLeast(1)).coerceAtMost(1.6f))
                                ev.changes.forEach { it.consume() }
                            } else if (!zooming) {
                                val ch = ev.changes.firstOrNull { it.id == down.id } ?: ev.changes.first()
                                val d = ch.positionChange()
                                tx += d.x; ty += d.y
                                vt.addPosition(ch.uptimeMillis, ch.position)
                                if (!scrolling && abs(tx) > touchSlop && abs(tx) > abs(ty)) { scrolling = true; pp.beginScrub() }
                                if (scrolling) {
                                    pp.seekTo((pp.timeMs - d.x / z).toLong().coerceIn(0, proj.totalMs))
                                    ch.consume()
                                }
                            }
                        } while (ev.changes.any { it.pressed })
                        if (scrolling) {
                            val v = vt.calculateVelocity().x
                            if (abs(v) > 300f) {
                                flingJob = scope.launch {
                                    var last = 0f
                                    try {
                                        AnimationState(0f, v).animateDecay(decay) {
                                            val dd = value - last; last = value
                                            pp.seekTo((pp.timeMs - dd / z).toLong().coerceIn(0, proj.totalMs))
                                        }
                                    } finally { pp.endScrub() }
                                }
                            } else pp.endScrub()
                        } else if (!aborted && !zooming && abs(tx) < touchSlop && abs(ty) < touchSlop) {
                            val up = currentEvent.changes.firstOrNull()
                            if (up == null || !up.isConsumed) vm.deselect()
                        }
                    }
                }
        ) {
            val w = constraints.maxWidth.toFloat()
            val center = w / 2f
            // coarse visible window (content px) -> recomposes only when crossing a page
            val page by remember(w) { derivedStateOf { floor(pp.timeMs * z / (w / 2f)).toInt() } }
            val winStart = (page - 2) * (w / 2f)
            val winEnd = (page + 3) * (w / 2f)
            val contentOffset = Modifier.offset { IntOffset((center - pp.timeMs * z).roundToInt(), 0) }

            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Ruler(vm, z, center)
                // ---------------------------------------------------------------- video track
                Box(Modifier.fillMaxWidth().height(trackH + 8.dp).padding(vertical = 4.dp)) {
                    Box(contentOffset.fillMaxHeight()) {
                        val clips = project.clips
                        val offsets = LongArray(clips.size + 1)
                        clips.forEachIndexed { i, c -> offsets[i + 1] = offsets[i] + c.durationMs }
                        val trimShift = clipTrim?.let { tr ->
                            val i = clips.indexOfFirst { it.id == tr.id }
                            if (i >= 0 && !tr.left) ((tr.end - clips[i].endMs) / clips[i].speed).toLong() else 0L
                        } ?: 0L
                        val trimIdx = clipTrim?.let { tr -> clips.indexOfFirst { it.id == tr.id } } ?: -1
                        for ((i, c) in clips.withIndex()) {
                            var xs = offsets[i]
                            var len = c.durationMs
                            if (i == trimIdx) {
                                val tr = clipTrim!!
                                if (tr.left) { xs += ((tr.start - c.startMs) / c.speed).toLong(); len = ((c.endMs - tr.start) / c.speed).toLong() }
                                else len = ((tr.end - c.startMs) / c.speed).toLong()
                            } else if (trimIdx in 0 until i) xs += trimShift
                            val xPx = xs * z
                            val wPx = (len * z).coerceAtLeast(2f)
                            if (xPx + wPx < winStart || xPx > winEnd) continue
                            val sel = selection?.kind == SelKind.CLIP && selection.id == c.id
                            ClipBox(
                                vm, c, i, xPx, wPx, z, trackH, sel, dimmed = reorder?.id == c.id,
                                winStart = winStart, winEnd = winEnd,
                                onReorderStart = { reorder = Reorder(c.id, i, xPx + wPx / 2f); haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                                onReorderDrag = { dx -> reorder = reorder?.let { it.copy(fingerX = it.fingerX + dx) } },
                                onReorderEnd = {
                                    reorder?.let { r ->
                                        val others = clips.indices.filter { it != r.from }
                                        val to = others.count { k -> (offsets[k] + clips[k].durationMs / 2) * z < r.fingerX }
                                        if (to != r.from) vm.moveClip(r.from, to)
                                    }
                                    reorder = null
                                },
                            )
                            if (sel && reorder == null) {
                                TrimHandle(xPx - with(density) { 16.dp.toPx() }, trackH, left = true, onDrag = { totalPx ->
                                    val src = (c.startMs + totalPx / z * c.speed).toLong()
                                    var ns = src.coerceIn(0, c.endMs - 100)
                                    val edgeOut = offsets[i] + ((ns - c.startMs) / c.speed).toLong()
                                    snap(edgeOut, null)?.let { s -> ns = (c.startMs + (s - offsets[i]) * c.speed).toLong().coerceIn(0, c.endMs - 100) }
                                    clipTrim = ClipTrim(c.id, ns, c.endMs, true)
                                }, onEnd = {
                                    clipTrim?.let { tr -> vm.updateClip(tr.id) { it.copy(startMs = tr.start) } }
                                    clipTrim = null; lastSnap = null
                                })
                                TrimHandle(xPx + wPx, trackH, left = false, onDrag = { totalPx ->
                                    val src = (c.endMs + totalPx / z * c.speed).toLong()
                                    var ne = src.coerceIn(c.startMs + 100, c.sourceDurationMs)
                                    val edgeOut = offsets[i] + ((ne - c.startMs) / c.speed).toLong()
                                    snap(edgeOut, null)?.let { s -> ne = (c.startMs + (s - offsets[i]) * c.speed).toLong().coerceIn(c.startMs + 100, c.sourceDurationMs) }
                                    clipTrim = ClipTrim(c.id, c.startMs, ne, false)
                                }, onEnd = {
                                    clipTrim?.let { tr -> vm.updateClip(tr.id) { it.copy(endMs = tr.end) } }
                                    clipTrim = null; lastSnap = null
                                })
                            }
                        }
                        // transition buttons
                        if (clipTrim == null && reorder == null) for (i in 1 until clips.size) {
                            val x = offsets[i] * z
                            if (x < winStart || x > winEnd) continue
                            val c = clips[i]
                            val has = c.transitionIn != "none"
                            Box(
                                Modifier.offset { IntOffset((x - 11.dp.toPx()).roundToInt(), (trackH / 2 - 11.dp).roundToPx()) }
                                    .size(22.dp).clip(RoundedCornerShape(5.dp))
                                    .background(if (has) C.Accent else Color.White)
                                    .pointerInput(c.id) { detectTapGestures { vm.select(SelKind.CLIP, c.id); vm.openPanel("transition") } },
                                contentAlignment = Alignment.Center,
                            ) { Text(if (has) "⧓" else "|", color = if (has) Color.White else Color.Black, fontSize = 12.sp, fontWeight = FontWeight.Bold) }
                        }
                        // reorder ghost + insertion marker
                        reorder?.let { r ->
                            val c = clips.getOrNull(r.from)
                            if (c != null) {
                                val others = clips.indices.filter { it != r.from }
                                val to = others.count { k -> (offsets[k] + clips[k].durationMs / 2) * z < r.fingerX }
                                val markerMs = if (to <= 0) 0L else { val k = others[to - 1]; offsets[k] + clips[k].durationMs }
                                Box(Modifier.offset { IntOffset((markerMs * z).roundToInt() - 2, 0) }.width(4.dp).height(trackH).background(C.Accent))
                                val gw = with(density) { 64.dp.toPx() }
                                Box(
                                    Modifier.offset { IntOffset((r.fingerX - gw / 2).roundToInt(), -6.dp.roundToPx()) }
                                        .size(64.dp, trackH).clip(RoundedCornerShape(8.dp)).border(2.dp, C.Accent, RoundedCornerShape(8.dp))
                                        .graphicsLayer { alpha = 0.9f }
                                ) { ThumbTile(c, c.startMs + 200, Modifier.fillMaxSize()) }
                            }
                        }
                    }
                    // pinned add button
                    Box(
                        Modifier.align(Alignment.CenterEnd).padding(end = 8.dp).size(40.dp).clip(RoundedCornerShape(10.dp))
                            .background(Color.White).clickable(onClick = onAddMedia),
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Filled.Add, "הוסף מדיה", tint = Color.Black) }
                }

                // ---------------------------------------------------------------- lanes
                val texts = project.texts.filter { it.kind != "caption" }.map { LaneEntry(it.id, SelKind.TEXT, it.startMs, it.endMs, "T  " + it.text, C.Text) }
                val caps = project.texts.filter { it.kind == "caption" }.map { LaneEntry(it.id, SelKind.TEXT, it.startMs, it.endMs, it.text, C.Caption) }
                val ovs = project.overlays.map {
                    LaneEntry(it.id, SelKind.OVERLAY, it.startMs, it.endMs,
                        if (it.kind == "sticker") it.emoji else (if (it.kind == "video") "▶ " else "🖼 ") + it.name,
                        if (it.kind == "sticker") C.Sticker else C.Overlay)
                }
                val auds = project.audios.map { a ->
                    val r = pp.audioRange(a, project)
                    LaneEntry(a.id, SelKind.AUDIO, a.startMs, r.last + 1,
                        (if (a.kind == "voiceover") "🎙 " else "♪ ") + a.name,
                        when (a.kind) { "voiceover" -> C.Voice; "sfx" -> C.Sfx; else -> C.Music },
                        minLeftStart = a.startMs - a.sourceStartMs,
                        maxEnd = if (a.loop || a.sourceDurationMs <= 0) Long.MAX_VALUE else a.startMs + (a.sourceDurationMs - a.sourceStartMs),
                        audio = a)
                }
                val lanes = listOf(texts, caps, ovs, auds.filter { it.audio?.kind != "voiceover" }, auds.filter { it.audio?.kind == "voiceover" })
                for (entries in lanes) {
                    if (entries.isEmpty()) continue
                    for (row in pack(entries, itemDraft)) {
                        Box(Modifier.fillMaxWidth().height(laneH + 4.dp).padding(vertical = 2.dp)) {
                            Box(contentOffset.fillMaxHeight()) {
                                for (e in row) {
                                    val d = itemDraft?.takeIf { it.id == e.id }
                                    val s = d?.start ?: e.start
                                    val en = d?.end ?: e.end
                                    val xPx = s * z
                                    val wPx = ((en - s) * z).coerceAtLeast(with(density) { 6.dp.toPx() })
                                    if (xPx + wPx < winStart || xPx > winEnd) continue
                                    val sel = selection?.id == e.id
                                    LaneItem(e, xPx, wPx, laneH, sel, z,
                                        onSelect = { vm.select(e.kind, e.id) },
                                        onOpen = { vm.select(e.kind, e.id); vm.openPanel(when (e.kind) { SelKind.TEXT -> "text"; SelKind.OVERLAY -> "overlay"; else -> "audio_item" }) },
                                        onDrag = { edge, totalPx ->
                                            val dt = (totalPx / z).toLong()
                                            var ns = e.start; var ne = e.end
                                            when (edge) {
                                                Edge.MOVE -> {
                                                    val len = e.end - e.start
                                                    ns = (e.start + dt).coerceAtLeast(0)
                                                    val sS = snap(ns, e.id); val sE = snap(ns + len, e.id)
                                                    if (sS != null) ns = sS else if (sE != null) ns = (sE - len).coerceAtLeast(0)
                                                    ne = ns + len
                                                }
                                                Edge.LEFT -> {
                                                    ns = (e.start + dt).coerceIn(maxOf(0L, e.minLeftStart), e.end - 200)
                                                    snap(ns, e.id)?.let { ns = it.coerceIn(maxOf(0L, e.minLeftStart), e.end - 200) }
                                                }
                                                Edge.RIGHT -> {
                                                    ne = (e.end + dt).coerceIn(e.start + 200, e.maxEnd)
                                                    snap(ne, e.id)?.let { ne = it.coerceIn(e.start + 200, e.maxEnd) }
                                                }
                                            }
                                            itemDraft = ItemDraft(e.id, ns, ne)
                                        },
                                        onEnd = { edge ->
                                            itemDraft?.let { d -> commitItem(vm, proj, e, edge, d.start, d.end) }
                                            itemDraft = null; lastSnap = null
                                        },
                                    )
                                }
                            }
                        }
                    }
                }
                // quick-add chips for empty lanes
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (project.audios.isEmpty()) QuickChip("♪  הוסף שמע") { onQuickAdd("audio") }
                    if (texts.isEmpty()) QuickChip("T  הוסף טקסט") { onQuickAdd("text") }
                    if (caps.isEmpty() && project.clips.any { it.hasAudio }) QuickChip("💬  כתוביות") { onQuickAdd("captions") }
                }
            }
            // playhead
            Box(Modifier.align(Alignment.TopCenter).fillMaxHeight().width(2.dp).background(Color.White))
            Box(Modifier.align(Alignment.TopCenter).size(10.dp).clip(CircleShape).background(Color.White))
        }
    }
}

private fun commitItem(vm: EditorViewModel, p: Project, e: LaneEntry, edge: Edge, ns: Long, ne: Long) {
    when (e.kind) {
        SelKind.TEXT -> p.texts.firstOrNull { it.id == e.id }?.let { vm.updateText(it.copy(startMs = ns, endMs = ne)) }
        SelKind.OVERLAY -> p.overlays.firstOrNull { it.id == e.id }?.let { o ->
            val src = if (edge == Edge.LEFT && o.kind == "video") (o.sourceStartMs + (ns - o.startMs)).coerceAtLeast(0) else o.sourceStartMs
            vm.updateOverlay(o.copy(startMs = ns, endMs = ne, sourceStartMs = src))
        }
        SelKind.AUDIO -> p.audios.firstOrNull { it.id == e.id }?.let { a ->
            when (edge) {
                Edge.MOVE -> vm.updateAudio(a.copy(startMs = ns))
                Edge.LEFT -> vm.updateAudio(a.copy(startMs = ns, sourceStartMs = (a.sourceStartMs + (ns - a.startMs)).coerceAtLeast(0)))
                Edge.RIGHT -> {
                    val endSrc = a.sourceStartMs + (ne - a.startMs)
                    val cap = if (a.sourceDurationMs > 0) a.sourceDurationMs else Long.MAX_VALUE
                    vm.updateAudio(a.copy(sourceEndMs = endSrc.coerceAtMost(cap), loop = if (a.sourceDurationMs > 0 && endSrc > a.sourceDurationMs) a.loop else false))
                }
            }
        }
        else -> {}
    }
}

/** Greedy row packing so overlapping items stack (max 3 rows per lane type). */
private fun pack(entries: List<LaneEntry>, draft: ItemDraft?): List<List<LaneEntry>> {
    val rows = mutableListOf<MutableList<LaneEntry>>()
    val ends = mutableListOf<Long>()
    for (e in entries.sortedBy { it.start }) {
        val s = e.start
        val idx = ends.indexOfFirst { it <= s }
        if (idx >= 0) { rows[idx] += e; ends[idx] = maxOf(ends[idx], e.end) }
        else if (rows.size < 3) { rows += mutableListOf(e); ends += e.end }
        else { rows.last() += e; ends[ends.lastIndex] = maxOf(ends.last(), e.end) }
    }
    return rows
}

@Composable
private fun QuickChip(text: String, onClick: () -> Unit) {
    Box(
        Modifier.clip(RoundedCornerShape(8.dp)).background(C.Surface2).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 6.dp)
    ) { Text(text, fontSize = 12.sp, color = C.Muted) }
}

@Composable
private fun Ruler(vm: EditorViewModel, z: Float, center: Float) {
    val measurer = rememberTextMeasurer()
    val pp = vm.player
    val style = TextStyle(fontSize = 9.sp, color = C.Muted)
    Canvas(Modifier.fillMaxWidth().height(20.dp)) {
        val t = pp.timeMs
        val minGap = 70.dp.toPx()
        val steps = longArrayOf(100, 250, 500, 1000, 2000, 5000, 10000, 15000, 30000, 60000, 120000, 300000)
        val major = steps.firstOrNull { it * z >= minGap } ?: 600000
        val minor = major / 5
        val leftMs = (t - center / z).toLong().coerceAtLeast(0)
        val rightMs = (t + (size.width - center) / z).toLong()
        var m = (leftMs / minor) * minor
        while (m <= rightMs) {
            val x = center + (m - t) * z
            val isMajor = m % major == 0L
            drawLine(if (isMajor) C.Muted else C.Surface3, Offset(x, size.height), Offset(x, size.height - if (isMajor) 7.dp.toPx() else 4.dp.toPx()), 1.dp.toPx())
            if (isMajor) {
                val label = if (major < 1000) "%.1f".format(m / 1000f) else formatTick(m)
                drawText(measurer, label, Offset(x + 3.dp.toPx(), 0f), style)
            }
            m += minor
        }
    }
}

private fun formatTick(ms: Long): String {
    val s = ms / 1000
    return if (s >= 60) "%d:%02d".format(s / 60, s % 60) else "${s}s"
}

@Composable
private fun TrimHandle(xPx: Float, h: Dp, left: Boolean, onDrag: (Float) -> Unit, onEnd: () -> Unit) {
    val xNow by rememberUpdatedState(xPx)
    val onDragS by rememberUpdatedState(onDrag)
    val onEndS by rememberUpdatedState(onEnd)
    Box(
        Modifier.offset { IntOffset(xPx.roundToInt(), 0) }.size(16.dp, h)
            .clip(RoundedCornerShape(topStart = if (left) 6.dp else 0.dp, bottomStart = if (left) 6.dp else 0.dp, topEnd = if (left) 0.dp else 6.dp, bottomEnd = if (left) 0.dp else 6.dp))
            .background(Color.White)
            .followingDrag(left, { xNow }, { onDragS(it) }, { onEndS() }),
        contentAlignment = Alignment.Center,
    ) { Box(Modifier.size(3.dp, 18.dp).clip(CircleShape).background(Color(0xFF555555))) }
}

/**
 * Horizontal drag for an element that moves with the finger while dragging: compensates the element's own
 * displacement so [onDrag] receives the true total finger movement in px.
 */
private fun Modifier.followingDrag(key: Any, xNow: () -> Float, onDrag: (Float) -> Unit, onEnd: () -> Unit): Modifier = pointerInput(key) {
    var sum = 0f
    var x0 = 0f
    detectHorizontalDragGestures(
        onDragStart = { sum = 0f; x0 = xNow() },
        onDragEnd = { onEnd() },
        onDragCancel = { onEnd() },
    ) { ch, dx -> ch.consume(); sum += dx; onDrag(sum + (xNow() - x0)) }
}

@Composable
private fun ClipBox(
    vm: EditorViewModel, c: Clip, index: Int, xPx: Float, wPx: Float, z: Float, h: Dp, selected: Boolean, dimmed: Boolean,
    winStart: Float, winEnd: Float,
    onReorderStart: () -> Unit, onReorderDrag: (Float) -> Unit, onReorderEnd: () -> Unit,
) {
    val density = LocalDensity.current
    val wDp = with(density) { wPx.coerceAtMost(200_000f).toDp() }
    val tile = with(density) { 46.dp.toPx() }
    val rStart by rememberUpdatedState(onReorderStart)
    val rDrag by rememberUpdatedState(onReorderDrag)
    val rEnd by rememberUpdatedState(onReorderEnd)
    val waveH = 14.dp
    Box(
        Modifier.offset { IntOffset(xPx.roundToInt(), 0) }.size(wDp, h)
            .graphicsLayer { alpha = if (dimmed) 0.35f else 1f }
            .clip(RoundedCornerShape(6.dp))
            .background(C.Surface2)
            .pointerInput(c.id, selected) { detectTapGestures { if (selected) vm.deselect() else vm.select(SelKind.CLIP, c.id) } }
            .pointerInput(c.id) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { rStart() },
                    onDragEnd = { rEnd() },
                    onDragCancel = { rEnd() },
                ) { ch, d -> ch.consume(); rDrag(d.x) }
            }
    ) {
        // filmstrip
        val n = ceil(wPx / tile).toInt().coerceAtLeast(1)
        val stepSrc = (tile / z * c.speed).toLong().coerceAtLeast(1)
        for (k in 0 until n) {
            val tx = xPx + k * tile
            if (tx + tile < winStart || tx > winEnd) continue
            val srcT = if (c.type == "image") 0L else {
                val raw = c.startMs + ((k * tile + tile / 2) / z * c.speed).toLong()
                val q = (stepSrc / 2).coerceAtLeast(250)
                ((raw / q) * q).coerceIn(c.startMs, (c.endMs - 50).coerceAtLeast(c.startMs))
            }
            ThumbTile(c, srcT, Modifier.offset { IntOffset((k * tile).roundToInt(), 0) }.size(with(density) { tile.toDp() }, h - if (c.hasAudio && c.type == "video") waveH else 0.dp))
        }
        if (c.hasAudio && c.type == "video") {
            ClipWave(c, Modifier.align(Alignment.BottomStart).fillMaxWidth().height(waveH).background(Color(0xFF1C2A36)))
        }
        // badges
        Row(Modifier.align(Alignment.TopStart).padding(3.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                formatMs(c.durationMs) + if (c.speed != 1f) "  ${trimNum(c.speed)}x" else "",
                fontSize = 9.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Clip,
                modifier = Modifier.clip(RoundedCornerShape(3.dp)).background(Color(0x99000000)).padding(horizontal = 3.dp),
            )
            if (c.volume == 0f && c.hasAudio) Icon(Icons.AutoMirrored.Filled.VolumeOff, null, tint = Color.White, modifier = Modifier.padding(start = 2.dp).size(12.dp))
            if (c.filter != "none") Text(" 🎨", fontSize = 9.sp)
            if (c.kenBurns != "none") Text(" 🎥", fontSize = 9.sp)
        }
        if (selected) Box(Modifier.fillMaxSize().border(2.dp, Color.White, RoundedCornerShape(6.dp)))
    }
}

private fun trimNum(f: Float) = if (f == f.toInt().toFloat()) f.toInt().toString() else "%.2f".format(f).trimEnd('0').trimEnd('.')

@Composable
fun ThumbTile(c: Clip, srcT: Long, modifier: Modifier) {
    val ctx = LocalContext.current
    val bmp by produceState<Bitmap?>(Thumbs.cached(c.uri, if (c.type == "image") 0 else srcT, 120), c.uri, srcT) {
        if (value == null) value = Thumbs.frame(ctx, c.uri, c.type, srcT, 120)
    }
    Box(modifier.background(Color(0xFF26242C))) {
        bmp?.let {
            Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()
                .graphicsLayer {
                    rotationZ = c.rotation.toFloat()
                    scaleX = if (c.flipH) -1f else 1f; scaleY = if (c.flipV) -1f else 1f
                })
        }
    }
}

@Composable
private fun ClipWave(c: Clip, modifier: Modifier) {
    val ctx = LocalContext.current
    val buckets = (c.trimmedMs / 40).toInt().coerceIn(32, 1500)
    val peaks by produceState(FloatArray(0), c.uri, c.startMs, c.endMs) {
        value = Thumbs.peaks(ctx, c.uri, c.startMs, c.endMs, buckets)
    }
    Canvas(modifier) {
        if (peaks.isEmpty()) {
            drawLine(Color(0xFF4F7FA8), Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 1f)
            return@Canvas
        }
        val step = 3.dp.toPx()
        var x = 0f
        val vol = c.volume.coerceIn(0f, 2f)
        while (x < size.width) {
            val idx = ((x / size.width) * peaks.size).toInt().coerceIn(0, peaks.lastIndex)
            val v = (peaks[idx] * vol).coerceIn(0.02f, 1f)
            val hh = v * size.height * 0.9f
            drawLine(Color(0xFF7FB2E0), Offset(x, (size.height - hh) / 2), Offset(x, (size.height + hh) / 2), 1.6.dp.toPx())
            x += step
        }
    }
}

@Composable
private fun LaneItem(
    e: LaneEntry, xPx: Float, wPx: Float, h: Dp, selected: Boolean, z: Float,
    onSelect: () -> Unit, onOpen: () -> Unit, onDrag: (Edge, Float) -> Unit, onEnd: (Edge) -> Unit,
) {
    val density = LocalDensity.current
    val ctx = LocalContext.current
    val dragS by rememberUpdatedState(onDrag)
    val endS by rememberUpdatedState(onEnd)
    val xNow by rememberUpdatedState(xPx)
    val rightNow by rememberUpdatedState(xPx + wPx)
    Box(
        Modifier.offset { IntOffset(xPx.roundToInt(), 0) }.size(with(density) { wPx.coerceAtMost(200_000f).toDp() }, h)
            .clip(RoundedCornerShape(5.dp))
            .background(e.color.copy(alpha = if (selected) 0.95f else 0.7f))
            .then(if (selected) Modifier.border(1.5.dp, Color.White, RoundedCornerShape(5.dp)) else Modifier)
            .pointerInput(e.id, selected) { detectTapGestures { if (selected) onOpen() else onSelect() } }
            .then(if (selected) Modifier.followingDrag(e.id, { xNow }, { dragS(Edge.MOVE, it) }, { endS(Edge.MOVE) }) else Modifier),
        contentAlignment = Alignment.CenterStart,
    ) {
        e.audio?.let { a ->
            val peaks by produceState(FloatArray(0), a.uri, a.sourceStartMs) {
                val len = if (a.sourceEndMs > 0) a.sourceEndMs else a.sourceDurationMs
                if (len > a.sourceStartMs) value = Thumbs.peaks(ctx, a.uri, a.sourceStartMs, len, ((len - a.sourceStartMs) / 60).toInt().coerceIn(32, 1500))
            }
            if (peaks.isNotEmpty()) Canvas(Modifier.fillMaxSize()) {
                val step = 3.dp.toPx()
                val srcLen = ((if (a.sourceEndMs > 0) a.sourceEndMs else a.sourceDurationMs) - a.sourceStartMs).coerceAtLeast(1)
                var x = 0f
                while (x < size.width) {
                    val ms = (x / z).toLong() % srcLen
                    val idx = (ms.toFloat() / srcLen * peaks.size).toInt().coerceIn(0, peaks.lastIndex)
                    val hh = peaks[idx].coerceIn(0.03f, 1f) * size.height * 0.85f
                    drawLine(Color(0x66FFFFFF), Offset(x, (size.height - hh) / 2), Offset(x, (size.height + hh) / 2), 1.5.dp.toPx())
                    x += step
                }
            }
        }
        Text(e.label, fontSize = 11.sp, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 6.dp))
    }
    if (selected) {
        for (left in listOf(true, false)) {
            val edge = if (left) Edge.LEFT else Edge.RIGHT
            Box(
                Modifier.offset { IntOffset((if (left) xPx - 12.dp.toPx() else xPx + wPx).roundToInt(), 0) }.size(12.dp, h)
                    .clip(RoundedCornerShape(3.dp)).background(Color.White)
                    .followingDrag("${e.id}$left", { if (left) xNow else rightNow }, { dragS(edge, it) }, { endS(edge) }),
                contentAlignment = Alignment.Center,
            ) { Box(Modifier.size(2.dp, 12.dp).background(Color(0xFF555555))) }
        }
    }
}
