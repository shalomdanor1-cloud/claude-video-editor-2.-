@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.claude.videoeditor.engine

import android.graphics.Bitmap
import android.graphics.Color
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.media3.common.Effect
import androidx.media3.common.OverlaySettings
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextOverlay
import com.claude.videoeditor.model.Clip
import com.claude.videoeditor.model.FILTERS
import com.claude.videoeditor.model.TextItem

/**
 * Video effects shared by the live preview (ExoPlayer.setVideoEffects) and the exporter.
 * All colour work runs in one GPU pass ([ClipRenderEffect]), so preview and export look identical.
 */
object VideoEffects {

    /** Colour only: filter (all keys of [FILTERS], blended by filterStrength), brightness, contrast, saturation, warmth, vignette. */
    fun colorEffects(clip: Clip): List<Effect> {
        val g = Looks.grade(clip)
        if (g.isIdentity) return emptyList()
        return listOf(ClipRenderEffect(ClipRenderSpec(grade = g)))
    }

    /**
     * CONTRACT: effects used for the live preview player (ExoPlayer.setVideoEffects) for this clip:
     * colour/filter + crop/rotate/flip (output = cropped, rotated content; the PlayerView handles aspect).
     * Ken Burns, transitions and canvas layout are export-only (they need the output timeline).
     */
    fun previewEffects(clip: Clip): List<Effect> {
        val s = ClipRenderSpec(
            rotation = clip.rotation, flipH = clip.flipH, flipV = clip.flipV,
            cropL = clip.cropL.coerceIn(0f, 0.45f), cropT = clip.cropT.coerceIn(0f, 0.45f),
            cropR = clip.cropR.coerceIn(0f, 0.45f), cropB = clip.cropB.coerceIn(0f, 0.45f),
            grade = Looks.grade(clip),
        )
        if (!s.hasGeometry && s.grade.isIdentity) return emptyList()
        return listOf(ClipRenderEffect(s))
    }

    /** Aspect ratio (w/h) of the clip as previewEffects outputs it (after rotation and crop). */
    fun previewAspect(clip: Clip): Float {
        val rot = ((clip.rotation % 360) + 360) % 360
        val w = if (rot == 90 || rot == 270) clip.height else clip.width
        val h = if (rot == 90 || rot == 270) clip.width else clip.height
        val cw = w * (1f - clip.cropL - clip.cropR).coerceIn(0.05f, 1f)
        val ch = h * (1f - clip.cropT - clip.cropB).coerceIn(0.05f, 1f)
        return if (ch > 0) cw / ch else 16f / 9f
    }

    /** Global fade from/to black over the output timeline. */
    fun fade(totalUs: Long, fadeUs: Long = 600_000): Effect = RgbMatrix { t, _ ->
        val k = minOf(1f, t.toFloat() / fadeUs, (totalUs - t).toFloat() / fadeUs).coerceIn(0f, 1f)
        val m = FloatArray(16)
        m[0] = k; m[5] = k; m[10] = k; m[15] = 1f
        m
    }

    /**
     * Renders a text item exactly as export does (font, outline, shadow, box, caption style) — useful for
     * UI previews. Size is relative to a frame of [frameW]x[frameH].
     */
    fun renderTextBitmap(context: android.content.Context, item: TextItem, captionStyle: String, frameW: Int, frameH: Int): Bitmap {
        TextRenderer.init(context)
        return TextRenderer.render(item.text, TextRenderer.styleFor(item, captionStyle), item.size, frameW, frameH)
    }

    // ------------------------------------------------------------------ legacy helpers (kept for compatibility)

    fun styledText(item: TextItem, frameHeight: Int): SpannableString {
        val s = SpannableString(" ${item.text} ")
        val px = (item.size * frameHeight).toInt().coerceAtLeast(12)
        s.setSpan(AbsoluteSizeSpan(px), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        s.setSpan(ForegroundColorSpan(item.color), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (item.bold) s.setSpan(StyleSpan(android.graphics.Typeface.BOLD), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (item.background) s.setSpan(BackgroundColorSpan(if (item.bgColor != 0) item.bgColor else Color.argb(150, 0, 0, 0)), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return s
    }

    /** Timed text overlay on the output timeline (simple; the exporter uses the richer TextRenderer). */
    fun textOverlay(item: TextItem, frameHeight: Int): TextOverlay {
        val text = styledText(item, frameHeight)
        val visible = StaticOverlaySettings.Builder().setBackgroundFrameAnchor(item.x, item.y).setRotationDegrees(-item.rotation).build()
        val hidden = StaticOverlaySettings.Builder().setBackgroundFrameAnchor(item.x, item.y).setAlphaScale(0f).build()
        val startUs = item.startMs * 1000
        val endUs = item.endMs * 1000
        return object : TextOverlay() {
            override fun getText(presentationTimeUs: Long): SpannableString = text
            override fun getOverlaySettings(presentationTimeUs: Long): OverlaySettings =
                if (presentationTimeUs in startUs until endUs) visible else hidden
        }
    }
}
