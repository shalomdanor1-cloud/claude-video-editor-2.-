@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.claude.videoeditor.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.SpannableString
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.text.style.ForegroundColorSpan
import androidx.media3.common.OverlaySettings
import androidx.media3.effect.BitmapOverlay
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextureOverlay
import com.claude.videoeditor.R
import com.claude.videoeditor.model.Overlay
import com.claude.videoeditor.model.TextItem
import com.google.common.collect.ImmutableList
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Text rendering shared by export (and usable by the UI for thumbnails): fonts, outline, shadow, boxes,
 * caption styles and per-frame animation state.
 */
object TextRenderer {
    @Volatile private var rounded: Typeface? = null
    @Volatile private var handwriting: Typeface? = null

    /** Loads bundled fonts (Varela Round, Amatic SC — SIL OFL). Safe to call many times. */
    fun init(context: Context) {
        if (rounded != null && handwriting != null) return
        try { rounded = context.resources.getFont(R.font.varela_round) } catch (_: Exception) {}
        try { handwriting = context.resources.getFont(R.font.amatic_sc_bold) } catch (_: Exception) {}
    }

    /** Typeface for a [TextItem.font] key. */
    fun typeface(font: String, bold: Boolean): Typeface {
        val style = if (bold) Typeface.BOLD else Typeface.NORMAL
        val base: Typeface = when (font) {
            "serif" -> Typeface.SERIF
            "mono" -> Typeface.MONOSPACE
            "condensed" -> Typeface.create("sans-serif-condensed", Typeface.NORMAL)
            "rounded" -> rounded ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)
            "handwriting" -> handwriting ?: Typeface.create("casual", Typeface.NORMAL)
            else -> Typeface.SANS_SERIF
        }
        return Typeface.create(base, style)
    }

    /** Resolved visual style for one text item. */
    data class Style(
        val color: Int,
        val highlight: Int,
        val outline: Boolean,
        val outlineColor: Int,
        val outlineWidth: Float, // fraction of text size
        val shadow: Boolean,
        val box: Boolean,
        val boxColor: Int,
        val font: String,
        val bold: Boolean,
        val sizeMul: Float,
        val karaoke: Boolean,
    )

    fun styleFor(item: TextItem, captionStyle: String): Style {
        if (item.kind != "caption") {
            return Style(item.color, 0xFFFFE500.toInt(), item.outline, 0xFF000000.toInt(), 0.12f, item.shadow,
                item.background, item.bgColor, item.font, item.bold, 1f, false)
        }
        return when (captionStyle) {
            "bold_yellow" -> Style(0xFFFFE500.toInt(), 0xFFFFFFFF.toInt(), true, 0xFF000000.toInt(), 0.2f, true, false, 0, item.font, true, 1.1f, false)
            "boxed" -> Style(0xFFFFFFFF.toInt(), 0xFFFFE500.toInt(), false, 0, 0f, false, true, 0xD0000000.toInt(), item.font, true, 1f, false)
            "karaoke" -> Style(0xFFFFFFFF.toInt(), 0xFFFFE500.toInt(), true, 0xFF000000.toInt(), 0.16f, true, false, 0, item.font, true, 1.05f, true)
            "minimal" -> Style(0xFFFFFFFF.toInt(), 0xFFFFE500.toInt(), false, 0, 0f, true, false, 0, item.font, false, 0.85f, false)
            else -> Style(0xFFFFFFFF.toInt(), 0xFFFFE500.toInt(), true, 0xFF000000.toInt(), 0.13f, true, false, 0, item.font, true, 1f, false)
        }
    }

    /**
     * Renders [text] into a tightly sized bitmap. [visibleChars] < 0 shows all characters (typewriter otherwise),
     * [highlightWord] >= 0 colours that word with [Style.highlight] (karaoke).
     */
    fun render(text: String, st: Style, sizeFrac: Float, frameW: Int, frameH: Int, visibleChars: Int = -1, highlightWord: Int = -1): Bitmap {
        val textPx = (sizeFrac * st.sizeMul * frameH).coerceIn(8f, frameH * 0.5f)
        val tf = typeface(st.font, st.bold)
        val fill = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            typeface = tf; textSize = textPx; color = st.color
            if (st.shadow && !st.outline) setShadowLayer(textPx * 0.12f, 0f, textPx * 0.06f, 0xB0000000.toInt())
        }
        val stroke = if (st.outline) TextPaint(fill).apply {
            this.style = Paint.Style.STROKE
            strokeWidth = textPx * st.outlineWidth
            strokeJoin = Paint.Join.ROUND
            strokeMiter = 10f
            color = st.outlineColor
            clearShadowLayer()
            if (st.shadow) setShadowLayer(textPx * 0.12f, 0f, textPx * 0.07f, 0xB0000000.toInt())
        } else null

        val maxW = (frameW * 0.9f).toInt().coerceAtLeast(16)
        val clean = text.ifEmpty { " " }
        val fillText = SpannableString(clean)
        val strokeText = SpannableString(clean)
        if (visibleChars in 0 until clean.length) {
            fillText.setSpan(ForegroundColorSpan(0), visibleChars, clean.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            strokeText.setSpan(ForegroundColorSpan(0), visibleChars, clean.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        if (highlightWord >= 0) wordRange(clean, highlightWord)?.let { (a, b) ->
            fillText.setSpan(ForegroundColorSpan(st.highlight), a, b, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        val desired = ceil(clean.split('\n').maxOf { StaticLayout.getDesiredWidth(it, fill) }).toInt() + 2
        val w = min(maxW, max(8, desired))
        fun layout(t: CharSequence, p: TextPaint) = StaticLayout.Builder.obtain(t, 0, t.length, p, w)
            .setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR)
            .setIncludePad(false)
            .setLineSpacing(0f, 1.05f)
            .build()
        val fl = layout(fillText, fill)
        val sl = stroke?.let { layout(strokeText, it) }
        val padX = if (st.box) textPx * 0.45f else textPx * 0.25f + (stroke?.strokeWidth ?: 0f)
        val padY = if (st.box) textPx * 0.25f else textPx * 0.2f + (stroke?.strokeWidth ?: 0f)
        val lw = (0 until fl.lineCount).maxOfOrNull { fl.getLineWidth(it) } ?: w.toFloat()
        val bw = (min(w.toFloat(), lw) + padX * 2).roundToInt().coerceAtLeast(2)
        val bh = (fl.height + padY * 2).roundToInt().coerceAtLeast(2)
        val bmp = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        if (st.box && st.boxColor ushr 24 != 0) {
            val bp = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = st.boxColor }
            val r = textPx * 0.28f
            c.drawRoundRect(RectF(0f, 0f, bw.toFloat(), bh.toFloat()), r, r, bp)
        }
        c.save()
        c.translate((bw - w) / 2f, padY)
        sl?.draw(c)
        fl.draw(c)
        c.restore()
        return bmp
    }

    /** [start,end) char range of the n-th whitespace separated word. */
    fun wordRange(text: String, n: Int): Pair<Int, Int>? {
        var idx = 0; var i = 0
        while (i < text.length) {
            while (i < text.length && text[i].isWhitespace()) i++
            if (i >= text.length) break
            val s = i
            while (i < text.length && !text[i].isWhitespace()) i++
            if (idx == n) return s to i
            idx++
        }
        return null
    }

    fun wordCount(text: String): Int = text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }

    /** Renders an emoji / sticker glyph so its width is about [widthPx]. */
    fun renderEmoji(emoji: String, widthPx: Int): Bitmap {
        // Colour-emoji fonts are bitmap fonts: render at a safe size and scale the bitmap up.
        val renderW = min(widthPx, 192).coerceAtLeast(8)
        val e = emoji.ifEmpty { "⭐" }
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { textSize = renderW * 0.82f }
        val tw = max(1f, p.measureText(e))
        p.textSize = p.textSize * (renderW * 0.9f / tw).coerceIn(0.2f, 3f)
        val fm = p.fontMetrics
        val h = ceil(fm.descent - fm.ascent).toInt() + 4
        val w = ceil(p.measureText(e)).toInt() + 4
        val bmp = Bitmap.createBitmap(max(2, w), max(2, h), Bitmap.Config.ARGB_8888)
        Canvas(bmp).drawText(e, 2f, -fm.ascent + 2f, p)
        if (widthPx <= renderW) return bmp
        val f = widthPx.toFloat() / bmp.width
        val up = Bitmap.createScaledBitmap(bmp, widthPx, (bmp.height * f).roundToInt().coerceAtLeast(2), true)
        if (up !== bmp) bmp.recycle()
        return up
    }
}

// ============================================================================ timeline overlay engine

/** Something drawn on top of the video for [startUs, endUs) of the OUTPUT timeline. */
internal abstract class TimedElement(val startUs: Long, val endUs: Long) {
    /** Bitmap variant for local time (changes => re-render, e.g. typewriter progress). */
    open fun variant(localUs: Long): Int = 0
    abstract fun render(variant: Int): Bitmap?
    abstract fun settings(localUs: Long): OverlaySettings
    /** Whether rendered bitmaps may be dropped (re-rendered on demand). */
    open val cacheable: Boolean get() = false
}

/** One overlay "lane": a single GPU overlay that shows whichever of its non-overlapping elements is active. */
internal class LaneOverlay(elements: List<TimedElement>) : BitmapOverlay() {
    private val items = elements.sortedBy { it.startUs }
    private val empty: Bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
    private var cursor = 0
    private var curEl: TimedElement? = null
    private var curVariant = Int.MIN_VALUE
    private var curBmp: Bitmap? = null
    private val keep = HashMap<TimedElement, Bitmap>()

    private fun active(t: Long): TimedElement? {
        if (items.isEmpty()) return null
        if (cursor >= items.size || items[cursor].startUs > t) cursor = 0
        while (cursor < items.size && items[cursor].endUs <= t) cursor++
        val e = items.getOrNull(cursor) ?: return null
        return if (t >= e.startUs && t < e.endUs) e else null
    }

    override fun getBitmap(presentationTimeUs: Long): Bitmap {
        val e = active(presentationTimeUs) ?: return empty
        val v = e.variant(presentationTimeUs - e.startUs)
        if (e === curEl && v == curVariant) curBmp?.let { return it }
        val bmp = if (e.cacheable) keep.getOrPut(e) { (try { e.render(v) } catch (_: Throwable) { null }) ?: empty } else (try { e.render(v) } catch (_: Throwable) { null } ?: empty)
        val old = curBmp
        if (old != null && old !== empty && old !== bmp && !keep.containsValue(old)) old.recycle()
        curEl = e; curVariant = v; curBmp = bmp
        return bmp
    }

    override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings {
        val e = active(presentationTimeUs) ?: return HIDDEN
        return e.settings(presentationTimeUs - e.startUs)
    }

    companion object {
        val HIDDEN: OverlaySettings = StaticOverlaySettings.Builder().setAlphaScale(0f).build()

        /** Packs elements into the minimum number of non-overlapping lanes (greedy interval partitioning). */
        fun pack(elements: List<TimedElement>): List<LaneOverlay> {
            val lanes = ArrayList<MutableList<TimedElement>>()
            val laneEnd = ArrayList<Long>()
            for (e in elements.sortedBy { it.startUs }) {
                var placed = false
                for (i in lanes.indices) if (laneEnd[i] <= e.startUs) { lanes[i] += e; laneEnd[i] = e.endUs; placed = true; break }
                if (!placed) { lanes += mutableListOf(e); laneEnd += e.endUs }
            }
            return lanes.map { LaneOverlay(it) }
        }

        /** Groups overlays into OverlayEffects of at most 7 overlays each (GPU sampler limits). */
        fun effects(overlays: List<TextureOverlay>): List<OverlayEffect> =
            overlays.chunked(7).map { OverlayEffect(ImmutableList.copyOf(it)) }
    }
}

// ---------------------------------------------------------------------------- animation helpers

internal object Anim {
    fun easeOutCubic(t: Float): Float { val x = 1f - t.coerceIn(0f, 1f); return 1f - x * x * x }
    fun easeOutBack(t: Float): Float {
        val c1 = 1.70158f; val c3 = c1 + 1f; val x = t.coerceIn(0f, 1f) - 1f
        return 1f + c3 * x * x * x + c1 * x * x
    }
    fun easeOutBounce(t0: Float): Float {
        var t = t0.coerceIn(0f, 1f)
        val n1 = 7.5625f; val d1 = 2.75f
        return when {
            t < 1f / d1 -> n1 * t * t
            t < 2f / d1 -> { t -= 1.5f / d1; n1 * t * t + 0.75f }
            t < 2.5f / d1 -> { t -= 2.25f / d1; n1 * t * t + 0.9375f }
            else -> { t -= 2.625f / d1; n1 * t * t + 0.984375f }
        }
    }
}

/** A [TextItem] (title or caption) with style + animation. */
internal class TextElement(
    private val item: TextItem,
    private val style: TextRenderer.Style,
    private val frameW: Int,
    private val frameH: Int,
    private val animation: String,
) : TimedElement(item.startMs * 1000, max(item.startMs + 1, item.endMs) * 1000) {
    private val durUs = endUs - startUs
    private val text = item.text
    private val words = TextRenderer.wordCount(text)
    private val inUs = min(350_000L, durUs / 3)
    private val typeUs = min(max(300_000L, text.length * 55_000L), (durUs * 0.7).toLong()).coerceAtLeast(1)

    override val cacheable: Boolean get() = animation != "typewriter" && !style.karaoke

    override fun variant(localUs: Long): Int {
        var v = 0
        if (animation == "typewriter") {
            v = ceil(text.length * (localUs.toFloat() / typeUs).coerceIn(0f, 1f)).toInt().coerceIn(0, text.length)
        }
        if (style.karaoke && words > 1) {
            // highlight the word being spoken, proportional to character position
            val pos = (localUs.toFloat() / durUs).coerceIn(0f, 0.999f) * text.length
            var idx = 0; var i = 0; var w = -1
            while (i < text.length) {
                while (i < text.length && text[i].isWhitespace()) i++
                if (i >= text.length) break
                val s = i
                while (i < text.length && !text[i].isWhitespace()) i++
                if (pos >= s) w = idx
                idx++
            }
            v = v * 1000 + max(0, w) + 1
        }
        return v
    }

    override fun render(variant: Int): Bitmap? {
        var visible = -1; var hl = -1
        if (style.karaoke && words > 1) { hl = variant % 1000 - 1; if (animation == "typewriter") visible = variant / 1000 }
        else if (animation == "typewriter") visible = variant
        if (visible >= text.length) visible = -1
        return TextRenderer.render(text, style, item.size, frameW, frameH, visible, hl)
    }

    override fun settings(localUs: Long): OverlaySettings {
        val tin = if (inUs > 0) localUs.toFloat() / inUs else 1f
        val tout = if (inUs > 0) (durUs - localUs).toFloat() / inUs else 1f
        var alpha = 1f; var scale = 1f; var dy = 0f
        when (animation) {
            "fade" -> alpha = min(1f, min(tin, tout))
            "pop" -> { scale = 0.5f + 0.5f * Anim.easeOutBack(tin); alpha = min(1f, min(tin * 2.5f, tout)) }
            "slide_up" -> { dy = -0.12f * (1f - Anim.easeOutCubic(tin)); alpha = min(1f, min(tin, tout)) }
            "bounce" -> {
                val t = localUs / 650_000f
                dy = 0.14f * (1f - Anim.easeOutBounce(t)); alpha = min(1f, min(tin * 3f, tout))
            }
            "typewriter" -> alpha = min(1f, tout * 2f)
        }
        return StaticOverlaySettings.Builder()
            .setBackgroundFrameAnchor(item.x.coerceIn(-1f, 1f), (item.y + dy).coerceIn(-1.2f, 1.2f))
            .setScale(scale.coerceAtLeast(0.01f), scale.coerceAtLeast(0.01f))
            .setRotationDegrees(-item.rotation)
            .setAlphaScale(alpha.coerceIn(0f, 1f))
            .build()
    }
}

/** Image or sticker overlay. Bitmap is rendered at its final pixel size (scale = width fraction of frame). */
internal class PictureElement(
    private val context: Context,
    private val ov: Overlay,
    private val frameW: Int,
) : TimedElement(ov.startMs * 1000, max(ov.startMs + 1, ov.endMs) * 1000) {
    override val cacheable: Boolean get() = true
    private val targetW = (ov.scale.coerceIn(0.02f, 3f) * frameW).roundToInt().coerceIn(8, 4096)
    private val fadeUs = min(200_000L, (endUs - startUs) / 4)

    override fun render(variant: Int): Bitmap? = when (ov.kind) {
        "sticker" -> TextRenderer.renderEmoji(ov.emoji, targetW)
        else -> decodeScaled(context, Uri.parse(ov.uri), targetW)
    }

    override fun settings(localUs: Long): OverlaySettings {
        val a = if (fadeUs > 0) min(1f, min(localUs.toFloat() / fadeUs, (endUs - startUs - localUs).toFloat() / fadeUs)) else 1f
        return StaticOverlaySettings.Builder()
            .setBackgroundFrameAnchor(ov.x.coerceIn(-1.5f, 1.5f), ov.y.coerceIn(-1.5f, 1.5f))
            .setRotationDegrees(-ov.rotation)
            .setAlphaScale((ov.opacity.coerceIn(0f, 1f) * a).coerceIn(0f, 1f))
            .build()
    }

    companion object {
        /** Decodes an image (EXIF-rotated) to exactly [targetW] wide, keeping aspect. */
        fun decodeScaled(context: Context, uri: Uri, targetW: Int): Bitmap? = try {
            val src = ImageDecoder.createSource(context.contentResolver, uri)
            ImageDecoder.decodeBitmap(src) { dec, info, _ ->
                val w = info.size.width.coerceAtLeast(1); val h = info.size.height.coerceAtLeast(1)
                dec.setTargetSize(targetW, (targetW.toLong() * h / w).toInt().coerceAtLeast(1))
                dec.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (_: Exception) { null }
    }
}
