@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.claude.videoeditor.ui

import android.graphics.Bitmap
import android.os.Build
import android.view.TextureView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.material3.Text
import androidx.media3.exoplayer.ExoPlayer
import com.claude.videoeditor.EditorViewModel
import com.claude.videoeditor.SelKind
import com.claude.videoeditor.Selection
import com.claude.videoeditor.ai.ProjectOps
import com.claude.videoeditor.media.Thumbs
import com.claude.videoeditor.model.Clip
import com.claude.videoeditor.model.Overlay
import com.claude.videoeditor.model.Project
import com.claude.videoeditor.model.TextItem
import com.claude.videoeditor.player.PreviewPlayer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/** Transient gesture transform for the selected text/overlay (committed on gesture end). */
class LiveTransform {
    var id by mutableStateOf<String?>(null)
    var dx by mutableFloatStateOf(0f)     // in -1..1 units
    var dy by mutableFloatStateOf(0f)
    var scale by mutableFloatStateOf(1f)
    var rot by mutableFloatStateOf(0f)
    fun reset() { id = null; dx = 0f; dy = 0f; scale = 1f; rot = 0f }
}

fun Modifier.centerAt(cx: Float, cy: Float) = layout { m, c ->
    val p = m.measure(Constraints(maxWidth = c.maxWidth.coerceAtLeast(1), maxHeight = c.maxHeight.coerceAtLeast(1)))
    layout(c.maxWidth, c.maxHeight) { p.place((cx - p.width / 2f).roundToInt(), (cy - p.height / 2f).roundToInt()) }
}

@Composable
fun PreviewStage(vm: EditorViewModel, project: Project, selection: Selection?, modifier: Modifier = Modifier) {
    val pp = vm.player
    val (ow, oh) = project.outputSize()
    val ratio = ow.toFloat() / oh
    val live = remember { LiveTransform() }
    val sel by rememberUpdatedState(selection)
    val proj by rememberUpdatedState(project)
    val touchSlop = LocalViewConfiguration.current.touchSlop

    BoxWithConstraints(modifier.background(Color(0xFF060608)), contentAlignment = Alignment.Center) {
        val maxW = constraints.maxWidth.toFloat()
        val maxH = constraints.maxHeight.toFloat()
        val (sw, sh) = if (maxW / maxH > ratio) (maxH * ratio) to maxH else maxW to (maxW / ratio)
        val density = LocalDensity.current
        val swDp = with(density) { sw.toDp() }
        val shDp = with(density) { sh.toDp() }
        val t = pp.timeMs
        val ci = ProjectOps.clipIndexAt(project, t)
        val clip = project.clips.getOrNull(ci)

        val bg = when {
            project.fill -> Color.Black
            project.background == "white" -> Color.White
            project.background == "color" -> Color(project.backgroundColor)
            else -> Color.Black
        }
        Box(
            Modifier.size(swDp, shDp).clipToBounds().background(bg)
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { if (sel != null) vm.deselect() else pp.toggle() },
                        onDoubleTap = { pp.toggle() },
                    )
                }
                // two-finger pinch/rotate anywhere on the stage transforms the selected text/overlay
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        var active = false
                        do {
                            val ev = awaitPointerEvent()
                            val s = sel
                            if (ev.changes.any { it.isConsumed }) break
                            if (ev.changes.count { it.pressed } >= 2 && s != null && (s.kind == SelKind.TEXT || s.kind == SelKind.OVERLAY)) {
                                if (!active) { live.reset(); live.id = s.id; active = true }
                                live.scale *= ev.calculateZoom()
                                live.rot += ev.calculateRotation()
                                ev.changes.forEach { it.consume() }
                            }
                        } while (ev.changes.any { it.pressed })
                        if (active) commitLive(vm, proj, live)
                    }
                }
        ) {
            if (clip != null) {
                if (!project.fill && project.background == "blur") BlurBackdrop(clip)
                val off = project.offsetOf(ci)
                val inClip = t - off
                // transition-in approximation
                val tr = if (ci > 0 && clip.transitionIn != "none" && inClip < clip.transitionMs) (inClip.toFloat() / clip.transitionMs).coerceIn(0f, 1f) else 1f
                val kb = kenBurns(clip, (inClip.toFloat() / clip.durationMs.coerceAtLeast(1)).coerceIn(0f, 1f))
                Box(
                    Modifier.fillMaxSize()
                        .graphicsLayer {
                            if (tr < 1f) when (clip.transitionIn) {
                                "fade", "dissolve" -> alpha = tr
                                "slide_left" -> translationX = (1 - tr) * size.width
                                "slide_right" -> translationX = -(1 - tr) * size.width
                                "slide_up" -> translationY = (1 - tr) * size.height
                                "zoom" -> { scaleX = 0.6f + 0.4f * tr; scaleY = 0.6f + 0.4f * tr; alpha = tr }
                                "blur" -> if (Build.VERSION.SDK_INT >= 31 && tr < 0.98f) renderEffect = BlurEffect((1 - tr) * 40f, (1 - tr) * 40f, TileMode.Clamp) else alpha = tr
                            }
                        }
                        .drawWithContent {
                            if (clip.transitionIn == "wipe" && tr < 1f) clipRect(right = size.width * tr) { this@drawWithContent.drawContent() }
                            else drawContent()
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    VideoSurface(pp, clip, sw, sh, project.fill, kb, visible = clip.type != "image")
                    if (clip.type == "image") ImageClipLayer(clip, sw, sh, project.fill, kb, pp.engineGeometry)
                }
                if (clip.transitionIn == "flash" && tr < 1f) Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 1f - tr)))
            }

            // overlays (PiP / images / stickers)
            project.overlays.forEach { o ->
                if (t in o.startMs until o.endMs || selection?.id == o.id) {
                    OverlayItem(vm, o, sw, sh, selected = selection?.id == o.id, dim = t !in o.startMs until o.endMs, live = live, touchSlop = touchSlop, player = pp.overlayPlayers[o.id])
                }
            }
            // texts and captions
            project.texts.forEach { item ->
                val visible = t in item.startMs until item.endMs
                if (visible || selection?.id == item.id) {
                    TextLayer(vm, item, project.captionStyle, t, sw, sh, selected = selection?.id == item.id, dim = !visible, live = live, touchSlop = touchSlop)
                }
            }
            if (project.fadeInOut && project.totalMs > 0) {
                val k = minOf(1f, t / 600f, (project.totalMs - t) / 600f).coerceIn(0f, 1f)
                if (k < 1f) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 1f - k)))
            }
        }
    }
}

private fun commitLive(vm: EditorViewModel, p: Project, live: LiveTransform) {
    val id = live.id ?: return
    p.texts.firstOrNull { it.id == id }?.let { t ->
        vm.updateText(t.copy(x = (t.x + live.dx).coerceIn(-1.2f, 1.2f), y = (t.y + live.dy).coerceIn(-1.2f, 1.2f),
            size = (t.size * live.scale).coerceIn(0.015f, 0.4f), rotation = normRot(t.rotation + live.rot)))
    }
    p.overlays.firstOrNull { it.id == id }?.let { o ->
        vm.updateOverlay(o.copy(x = (o.x + live.dx).coerceIn(-1.3f, 1.3f), y = (o.y + live.dy).coerceIn(-1.3f, 1.3f),
            scale = (o.scale * live.scale).coerceIn(0.03f, 2f), rotation = normRot(o.rotation + live.rot)))
    }
    live.reset()
}

private fun normRot(r: Float): Float { var v = r % 360f; if (v > 180f) v -= 360f; if (v < -180f) v += 360f; return v }

/** Ken Burns: (scale, panX fraction, panY fraction). */
private fun kenBurns(c: Clip, p: Float): Triple<Float, Float, Float> = when (c.kenBurns) {
    "zoom_in" -> Triple(1f + 0.15f * p, 0f, 0f)
    "zoom_out" -> Triple(1.15f - 0.15f * p, 0f, 0f)
    "pan_left" -> Triple(1.15f, 0.06f - 0.12f * p, 0f)
    "pan_right" -> Triple(1.15f, -0.06f + 0.12f * p, 0f)
    else -> Triple(1f, 0f, 0f)
}

private class Geo(val w: Float, val h: Float, val tx: Float, val ty: Float, val rot: Float, val sx: Float, val sy: Float)

/** Layout of a source frame [w0]x[h0] inside the stage with crop/rotate/flip/fit/fill and Ken Burns. */
private fun geometry(c: Clip, w0: Float, h0: Float, sw: Float, sh: Float, fill: Boolean, kb: Triple<Float, Float, Float>, engineGeometry: Boolean): Geo {
    val cl = if (engineGeometry) 0f else c.cropL; val cr = if (engineGeometry) 0f else c.cropR
    val ct = if (engineGeometry) 0f else c.cropT; val cb = if (engineGeometry) 0f else c.cropB
    val rot = if (engineGeometry) 0 else c.rotation
    val cw = w0 * (1 - cl - cr).coerceAtLeast(0.05f)
    val ch = h0 * (1 - ct - cb).coerceAtLeast(0.05f)
    val (dw, dh) = if (rot == 90 || rot == 270) ch to cw else cw to ch
    val s = if (fill) max(sw / dw, sh / dh) else min(sw / dw, sh / dh)
    val ox = w0 * (cl - cr) / 2f * s
    val oy = h0 * (ct - cb) / 2f * s
    val fx = if (!engineGeometry && c.flipH) -1f else 1f
    val fy = if (!engineGeometry && c.flipV) -1f else 1f
    val a = rot * PI.toFloat() / 180f
    val vx = ox * fx; val vy = oy * fy
    val rx = vx * cos(a) - vy * sin(a)
    val ry = vx * sin(a) + vy * cos(a)
    val k = kb.first
    return Geo(w0 * s, h0 * s, -rx * k + kb.second * sw, -ry * k + kb.third * sh, rot.toFloat(), fx * k, fy * k)
}

@Composable
private fun VideoSurface(pp: PreviewPlayer, clip: Clip, sw: Float, sh: Float, fill: Boolean, kb: Triple<Float, Float, Float>, visible: Boolean) {
    var w0 = (if (clip.width > 0) clip.width else pp.videoWidth.takeIf { it > 0 } ?: 1920).toFloat()
    var h0 = (if (clip.height > 0) clip.height else pp.videoHeight.takeIf { it > 0 } ?: 1080).toFloat()
    if (pp.engineGeometry) {
        // the engine's previewEffects already outputs the cropped + rotated (clockwise) frame: size the surface to that aspect
        w0 *= (1 - clip.cropL - clip.cropR).coerceAtLeast(0.05f)
        h0 *= (1 - clip.cropT - clip.cropB).coerceAtLeast(0.05f)
        if (clip.rotation == 90 || clip.rotation == 270) { val t = w0; w0 = h0; h0 = t }
    }
    val g = geometry(clip, w0, h0, sw, sh, fill, kb, pp.engineGeometry)
    val d = LocalDensity.current
    AndroidView(
        factory = { ctx -> TextureView(ctx).also { pp.main.setVideoTextureView(it) } },
        onRelease = { pp.main.clearVideoTextureView(it) },
        modifier = Modifier
            .requiredSize(with(d) { g.w.toDp() }, with(d) { g.h.toDp() })
            .graphicsLayer {
                rotationZ = g.rot; scaleX = g.sx; scaleY = g.sy; translationX = g.tx; translationY = g.ty
                alpha = if (visible) 1f else 0f
            },
    )
}

@Composable
private fun ImageClipLayer(clip: Clip, sw: Float, sh: Float, fill: Boolean, kb: Triple<Float, Float, Float>, engineGeometry: Boolean) {
    val ctx = LocalContext.current
    val bmp by produceState<Bitmap?>(Thumbs.cached(clip.uri, 0, 1280), clip.uri) {
        if (value == null) value = Thumbs.frame(ctx, clip.uri, "image", 0, 1280)
    }
    val b = bmp ?: return
    val g = geometry(clip, b.width.toFloat(), b.height.toFloat(), sw, sh, fill, kb, false)
    val d = LocalDensity.current
    Image(
        b.asImageBitmap(), null, contentScale = ContentScale.FillBounds,
        colorFilter = colorFilterFor(clip),
        modifier = Modifier
            .requiredSize(with(d) { g.w.toDp() }, with(d) { g.h.toDp() })
            .graphicsLayer { rotationZ = g.rot; scaleX = g.sx; scaleY = g.sy; translationX = g.tx; translationY = g.ty },
    )
    if (clip.vignette > 0f) Box(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Brush.radialGradient(
        listOf(Color.Transparent, Color.Black.copy(alpha = clip.vignette * 0.8f)))))
}

@Composable
private fun BlurBackdrop(clip: Clip) {
    val ctx = LocalContext.current
    val bmp by produceState<Bitmap?>(null, clip.uri, clip.startMs) {
        value = Thumbs.frame(ctx, clip.uri, clip.type, clip.startMs + 200, 240)
    }
    bmp?.let {
        Image(it.asImageBitmap(), null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize().blur(28.dp))
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.25f)))
    }
}

// ------------------------------------------------------------------ color approximation (images, filter tiles)

private fun mul(a: FloatArray, b: FloatArray): FloatArray {
    // 4x5 matrices: result = a * b (apply b first, then a)
    val r = FloatArray(20)
    for (i in 0..3) {
        for (j in 0..3) r[i * 5 + j] = (0..3).sumOf { k -> (a[i * 5 + k] * b[k * 5 + j]).toDouble() }.toFloat()
        r[i * 5 + 4] = (0..3).sumOf { k -> (a[i * 5 + k] * b[k * 5 + 4]).toDouble() }.toFloat() + a[i * 5 + 4]
    }
    return r
}

private fun identity() = floatArrayOf(1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
private fun scaleM(r: Float, g: Float, b: Float) = floatArrayOf(r, 0f, 0f, 0f, 0f, 0f, g, 0f, 0f, 0f, 0f, 0f, b, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
private fun satM(s: Float): FloatArray {
    val lr = 0.2126f * (1 - s); val lg = 0.7152f * (1 - s); val lb = 0.0722f * (1 - s)
    return floatArrayOf(lr + s, lg, lb, 0f, 0f, lr, lg + s, lb, 0f, 0f, lr, lg, lb + s, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
}
private fun contrastM(c: Float): FloatArray { val t = 128f * (1 - c); return floatArrayOf(c, 0f, 0f, 0f, t, 0f, c, 0f, 0f, t, 0f, 0f, c, 0f, t, 0f, 0f, 0f, 1f, 0f) }
private fun offsetM(o: Float) = floatArrayOf(1f, 0f, 0f, 0f, o, 0f, 1f, 0f, 0f, o, 0f, 0f, 1f, 0f, o, 0f, 0f, 0f, 1f, 0f)

fun filterMatrix(filter: String): FloatArray = when (filter) {
    "bw" -> satM(0f)
    "noir" -> mul(contrastM(1.4f), satM(0f))
    "sepia" -> floatArrayOf(0.393f, 0.769f, 0.189f, 0f, 0f, 0.349f, 0.686f, 0.168f, 0f, 0f, 0.272f, 0.534f, 0.131f, 0f, 0f, 0f, 0f, 0f, 1f, 0f)
    "warm" -> scaleM(1.12f, 1.03f, 0.88f)
    "cool" -> scaleM(0.9f, 1f, 1.12f)
    "golden" -> mul(scaleM(1.15f, 1.05f, 0.8f), satM(1.15f))
    "vivid" -> mul(contrastM(1.12f), satM(1.4f))
    "cinematic" -> mul(contrastM(1.2f), mul(scaleM(1.04f, 1f, 1.06f), satM(0.82f)))
    "teal_orange" -> mul(scaleM(1.1f, 1f, 1.08f), mul(contrastM(1.15f), satM(1.15f)))
    "film" -> mul(contrastM(0.92f), mul(scaleM(1.04f, 1.02f, 0.95f), satM(0.85f)))
    "vintage" -> mul(contrastM(0.92f), mul(scaleM(1.1f, 1.02f, 0.82f), satM(0.65f)))
    "fade" -> mul(offsetM(28f), mul(contrastM(0.8f), satM(0.8f)))
    "dramatic" -> mul(contrastM(1.45f), satM(0.85f))
    "pastel" -> mul(offsetM(20f), mul(contrastM(0.85f), satM(0.75f)))
    "cyberpunk" -> mul(scaleM(1.1f, 0.85f, 1.25f), mul(contrastM(1.2f), satM(1.3f)))
    "invert" -> floatArrayOf(-1f, 0f, 0f, 0f, 255f, 0f, -1f, 0f, 0f, 255f, 0f, 0f, -1f, 0f, 255f, 0f, 0f, 0f, 1f, 0f)
    else -> identity()
}

/** Approximate color filter for Compose images (photo clips and filter previews). */
fun colorMatrixFor(filter: String, strength: Float, brightness: Float, contrast: Float, saturation: Float, warmth: Float): FloatArray {
    var m = identity()
    if (filter != "none") {
        val f = filterMatrix(filter)
        val s = strength.coerceIn(0f, 1f)
        m = FloatArray(20) { i -> identity()[i] * (1 - s) + f[i] * s }
    }
    if (saturation != 0f) m = mul(satM(1f + saturation / 100f), m)
    if (warmth != 0f) m = mul(scaleM(1f + 0.15f * warmth, 1f, 1f - 0.15f * warmth), m)
    if (contrast != 0f) m = mul(contrastM(1f + contrast), m)
    if (brightness != 0f) m = mul(offsetM(brightness * 120f), m)
    return m
}

fun colorFilterFor(c: Clip): ColorFilter? {
    if (c.filter == "none" && c.brightness == 0f && c.contrast == 0f && c.saturation == 0f && c.warmth == 0f) return null
    return ColorFilter.colorMatrix(ColorMatrix(colorMatrixFor(c.filter, c.filterStrength, c.brightness, c.contrast, c.saturation, c.warmth)))
}

// ------------------------------------------------------------------ gestures for selected items

private fun Modifier.itemGestures(
    id: String,
    selected: Boolean,
    live: LiveTransform,
    sw: Float,
    sh: Float,
    touchSlop: Float,
    onSelect: () -> Unit,
    onTapSelected: () -> Unit,
    onEnd: () -> Unit,
): Modifier = this.pointerInput(id, selected, sw, sh) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        var total = Offset.Zero
        var transforming = false
        var multi = false
        do {
            val ev = awaitPointerEvent()
            val pressed = ev.changes.count { it.pressed }
            if (pressed >= 2) multi = true
            val pan = ev.calculatePan()
            total += pan
            if (!selected) {
                if (ev.changes.any { it.isConsumed }) break
                continue
            }
            if (!transforming && (multi || total.getDistance() > touchSlop)) {
                transforming = true
                live.reset(); live.id = id
            }
            if (transforming) {
                live.dx += pan.x / (sw / 2f)
                live.dy -= pan.y / (sh / 2f)
                if (multi) {
                    live.scale *= ev.calculateZoom()
                    live.rot += ev.calculateRotation()
                }
                ev.changes.forEach { it.consume() }
            }
        } while (ev.changes.any { it.pressed })
        if (transforming) onEnd()
        else {
            val up = currentEvent.changes.firstOrNull { it.id == down.id }
            if (up != null && !up.isConsumed && total.getDistance() <= touchSlop) {
                up.consume()
                if (selected) onTapSelected() else onSelect()
            }
        }
    }
}

// ------------------------------------------------------------------ overlays

@Composable
private fun OverlayItem(vm: EditorViewModel, o: Overlay, sw: Float, sh: Float, selected: Boolean, dim: Boolean, live: LiveTransform, touchSlop: Float, player: ExoPlayer?) {
    val isLive = live.id == o.id
    val x = o.x + if (isLive) live.dx else 0f
    val y = o.y + if (isLive) live.dy else 0f
    val scale = o.scale * if (isLive) live.scale else 1f
    val rot = o.rotation + if (isLive) live.rot else 0f
    val cx = (x + 1f) / 2f * sw
    val cy = (1f - y) / 2f * sh
    val wPx = (scale * sw).coerceAtLeast(8f)
    val d = LocalDensity.current
    val ctx = LocalContext.current
    Box(
        Modifier.centerAt(cx, cy)
            .itemGestures(o.id, selected, live, sw, sh, touchSlop,
                onSelect = { vm.select(SelKind.OVERLAY, o.id) },
                onTapSelected = { vm.openPanel("overlay") },
                onEnd = { commitLive(vm, vm.project.value, live) })
            .graphicsLayer { rotationZ = rot; alpha = (if (dim) 0.35f else 1f) * o.opacity }
            .then(if (selected) Modifier.border(1.5.dp, Color.White, RoundedCornerShape(4.dp)) else Modifier)
            .padding(2.dp)
    ) {
        when (o.kind) {
            "sticker" -> {
                val fs = with(d) { (wPx * 0.78f).toSp() }
                Text(o.emoji, fontSize = fs, lineHeight = fs)
            }
            "image" -> {
                val bmp by produceState<Bitmap?>(Thumbs.cached(o.uri, 0, 720), o.uri) { if (value == null) value = Thumbs.frame(ctx, o.uri, "image", 0, 720) }
                bmp?.let { b ->
                    val hPx = wPx * b.height / b.width.coerceAtLeast(1)
                    Image(b.asImageBitmap(), null, contentScale = ContentScale.FillBounds,
                        modifier = Modifier.size(with(d) { wPx.toDp() }, with(d) { hPx.toDp() }))
                }
            }
            else -> {
                val ar = if (o.width > 0 && o.height > 0) o.height.toFloat() / o.width else 9f / 16f
                val hPx = wPx * ar
                if (player != null) {
                    AndroidView(
                        factory = { c -> TextureView(c) },
                        update = { tv -> if (tv.tag !== player) { player.setVideoTextureView(tv); tv.tag = player } },
                        onRelease = { tv -> (tv.tag as? ExoPlayer)?.clearVideoTextureView(tv) },
                        modifier = Modifier.size(with(d) { wPx.toDp() }, with(d) { hPx.toDp() }),
                    )
                } else Box(Modifier.size(with(d) { wPx.toDp() }, with(d) { hPx.toDp() }).background(Color.DarkGray))
            }
        }
    }
}

// ------------------------------------------------------------------ texts

data class TStyle(
    val color: Color, val font: String, val bold: Boolean, val outline: Boolean, val outlineColor: Color,
    val shadow: Boolean, val bg: Boolean, val bgColor: Color, val sizeMul: Float, val karaoke: Boolean = false,
)

fun textStyleFor(item: TextItem, captionStyle: String): TStyle {
    if (item.kind != "caption") return TStyle(Color(item.color), item.font, item.bold, item.outline, Color.Black, item.shadow, item.background, Color(item.bgColor), 1f)
    return when (captionStyle) {
        "bold_yellow" -> TStyle(Color(0xFFFFD60A), item.font, true, true, Color.Black, true, false, Color.Transparent, 1.1f)
        "boxed" -> TStyle(Color.White, item.font, true, false, Color.Black, false, true, Color(0xE6000000), 1f)
        "karaoke" -> TStyle(Color.White, item.font, true, true, Color.Black, true, false, Color.Transparent, 1.05f, karaoke = true)
        "minimal" -> TStyle(Color.White, item.font, false, false, Color.Black, true, false, Color.Transparent, 0.9f)
        else -> TStyle(Color(item.color), item.font, true, false, Color.Black, true, true, Color(0x80000000), 1f)
    }
}

fun fontFamily(f: String): FontFamily = when (f) {
    "serif" -> FontFamily.Serif
    "mono" -> FontFamily.Monospace
    "condensed" -> FontFamily.SansSerif
    "handwriting" -> FontFamily.Cursive
    else -> FontFamily.Default
}

/** Renders styled text the way the exporter should: font, color, outline, shadow, background box. */
@Composable
fun StyledText(text: AnnotatedString, st: TStyle, fontPx: Float, maxWidthPx: Float, modifier: Modifier = Modifier) {
    val d = LocalDensity.current
    val fs = with(d) { fontPx.toSp() }
    val base = TextStyle(
        fontSize = fs, lineHeight = fs * 1.15f, fontFamily = fontFamily(st.font),
        fontWeight = if (st.bold) FontWeight.Bold else FontWeight.Normal, textAlign = TextAlign.Center,
        letterSpacing = if (st.font == "condensed") (-0.04f * fs.value).sp else 0.sp,
    )
    val pad = with(d) { (fontPx * 0.25f).toDp() }
    Box(
        modifier.widthIn(max = with(d) { maxWidthPx.toDp() })
            .then(if (st.bg) Modifier.background(st.bgColor, RoundedCornerShape(with(d) { (fontPx * 0.2f).toDp() })) else Modifier)
            .padding(horizontal = pad, vertical = pad / 2),
        contentAlignment = Alignment.Center,
    ) {
        if (st.outline) {
            val o = (fontPx * 0.06f).coerceAtLeast(1.5f)
            val offsets = listOf(-o to 0f, o to 0f, 0f to -o, 0f to o, -o * 0.7f to -o * 0.7f, o * 0.7f to o * 0.7f, -o * 0.7f to o * 0.7f, o * 0.7f to -o * 0.7f)
            offsets.forEach { (dx, dy) ->
                Text(AnnotatedString(text.text), style = base.copy(color = st.outlineColor), modifier = Modifier.graphicsLayer { translationX = dx; translationY = dy })
            }
        }
        Text(text, style = base.copy(color = st.color, shadow = if (st.shadow) Shadow(Color(0xB0000000), Offset(fontPx * 0.04f, fontPx * 0.05f), fontPx * 0.12f) else null))
    }
}

@Composable
private fun TextLayer(vm: EditorViewModel, item: TextItem, captionStyle: String, t: Long, sw: Float, sh: Float, selected: Boolean, dim: Boolean, live: LiveTransform, touchSlop: Float) {
    val isLive = live.id == item.id
    val x = item.x + if (isLive) live.dx else 0f
    val y = item.y + if (isLive) live.dy else 0f
    val size = item.size * if (isLive) live.scale else 1f
    val rot = item.rotation + if (isLive) live.rot else 0f
    val st = textStyleFor(item, captionStyle)
    val fontPx = size * sh * st.sizeMul
    val elapsed = (t - item.startMs).coerceAtLeast(0)
    val remaining = (item.endMs - t).coerceAtLeast(0)
    val dur = (item.endMs - item.startMs).coerceAtLeast(1)

    // animation approximations
    var alpha = 1f; var scale = 1f; var ty = 0f
    var shown = item.text
    if (!dim && !selected) when (item.animation) {
        "fade" -> alpha = minOf(1f, elapsed / 300f, remaining / 300f)
        "pop" -> if (elapsed < 300) { val p = elapsed / 300f; scale = 0.4f + 0.6f * easeOutBack(p); alpha = min(1f, p * 3) }
        "slide_up" -> if (elapsed < 400) { val p = elapsed / 400f; ty = (1 - p) * (1 - p) * 0.12f * sh; alpha = p }
        "bounce" -> if (elapsed < 900) { ty = -abs(sin(elapsed / 140.0)).toFloat() * 0.04f * sh * exp(-elapsed / 350.0).toFloat() }
        "typewriter" -> { val span = minOf(1500L, (dur * 0.6).toLong()).coerceAtLeast(1); shown = item.text.take(((elapsed.toFloat() / span).coerceIn(0f, 1f) * item.text.length).roundToInt()) }
    }
    val annotated = if (st.karaoke && !dim) {
        val words = shown.split(" ")
        val cur = ((elapsed.toFloat() / dur) * words.size).toInt().coerceIn(0, words.lastIndex.coerceAtLeast(0))
        buildAnnotatedString {
            words.forEachIndexed { i, w ->
                if (i == cur) withStyle(SpanStyle(color = C.Accent)) { append(w) } else append(w)
                if (i < words.lastIndex) append(" ")
            }
        }
    } else AnnotatedString(shown)

    val cx = (x + 1f) / 2f * sw
    val cy = (1f - y) / 2f * sh
    StyledText(
        annotated, st, fontPx, sw * 0.92f,
        Modifier.centerAt(cx, cy)
            .itemGestures(item.id, selected, live, sw, sh, touchSlop,
                onSelect = { vm.select(SelKind.TEXT, item.id) },
                onTapSelected = { vm.openPanel("text") },
                onEnd = { commitLive(vm, vm.project.value, live) })
            .graphicsLayer { rotationZ = rot; scaleX = scale; scaleY = scale; translationY = ty; this.alpha = alpha * (if (dim) 0.4f else 1f) }
            .then(if (selected) Modifier.border(1.5.dp, Color.White, RoundedCornerShape(4.dp)) else Modifier)
    )
}

private fun easeOutBack(x: Float): Float {
    val c1 = 1.70158f; val c3 = c1 + 1
    val p = x - 1
    return 1 + c3 * p * p * p + c1 * p * p
}
