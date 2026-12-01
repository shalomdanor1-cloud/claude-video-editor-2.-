@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.claude.videoeditor.engine

import android.graphics.Color
import android.text.SpannableString
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.media3.common.Effect
import androidx.media3.effect.Brightness
import androidx.media3.effect.Contrast
import androidx.media3.effect.HslAdjustment
import androidx.media3.common.OverlaySettings
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.RgbAdjustment
import androidx.media3.effect.RgbFilter
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.TextOverlay
import com.claude.videoeditor.model.Clip
import com.claude.videoeditor.model.TextItem

object VideoEffects {

    private fun matrix(vararg rows: Float): FloatArray {
        // rows given row-major 3x3, return 4x4 column-major
        val m = FloatArray(16)
        for (r in 0..2) for (c in 0..2) m[c * 4 + r] = rows[r * 3 + c]
        m[15] = 1f
        return m
    }

    private val SEPIA = matrix(
        0.393f, 0.769f, 0.189f,
        0.349f, 0.686f, 0.168f,
        0.272f, 0.534f, 0.131f,
    )

    fun colorEffects(clip: Clip): List<Effect> {
        val list = mutableListOf<Effect>()
        when (clip.filter) {
            "bw" -> list += RgbFilter.createGrayscaleFilter()
            "noir" -> { list += RgbFilter.createGrayscaleFilter(); list += Contrast(0.35f) }
            "invert" -> list += RgbFilter.createInvertedFilter()
            "sepia" -> list += RgbMatrix { _, _ -> SEPIA }
            "warm" -> list += RgbAdjustment.Builder().setRedScale(1.12f).setGreenScale(1.03f).setBlueScale(0.88f).build()
            "cool" -> list += RgbAdjustment.Builder().setRedScale(0.9f).setGreenScale(1.0f).setBlueScale(1.12f).build()
            "vivid" -> { list += HslAdjustment.Builder().adjustSaturation(35f).build(); list += Contrast(0.12f) }
            "cinematic" -> {
                list += HslAdjustment.Builder().adjustSaturation(-18f).build()
                list += RgbAdjustment.Builder().setRedScale(1.04f).setBlueScale(1.06f).build()
                list += Contrast(0.22f)
            }
            "vintage" -> {
                list += HslAdjustment.Builder().adjustSaturation(-35f).build()
                list += RgbAdjustment.Builder().setRedScale(1.1f).setGreenScale(1.02f).setBlueScale(0.82f).build()
                list += Contrast(-0.08f)
            }
        }
        if (clip.saturation != 0f) list += HslAdjustment.Builder().adjustSaturation(clip.saturation.coerceIn(-100f, 100f)).build()
        if (clip.brightness != 0f) list += Brightness(clip.brightness.coerceIn(-1f, 1f))
        if (clip.contrast != 0f) list += Contrast(clip.contrast.coerceIn(-0.99f, 0.99f))
        return list
    }

    /**
     * CONTRACT: effects used for the live preview player (ExoPlayer.setVideoEffects) for this clip:
     * color/filter + crop/rotate/flip where feasible. Engine owner keeps this in sync with export.
     */
    fun previewEffects(clip: Clip): List<Effect> = colorEffects(clip)

    /** Global fade from/to black over the output timeline. */
    fun fade(totalUs: Long, fadeUs: Long = 600_000): Effect = RgbMatrix { t, _ ->
        val k = minOf(1f, t.toFloat() / fadeUs, (totalUs - t).toFloat() / fadeUs).coerceIn(0f, 1f)
        val m = FloatArray(16)
        m[0] = k; m[5] = k; m[10] = k; m[15] = 1f
        m
    }

    fun styledText(item: TextItem, frameHeight: Int): SpannableString {
        val s = SpannableString(" ${item.text} ")
        val px = (item.size * frameHeight).toInt().coerceAtLeast(12)
        s.setSpan(AbsoluteSizeSpan(px), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        s.setSpan(ForegroundColorSpan(item.color), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        s.setSpan(StyleSpan(android.graphics.Typeface.BOLD), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        if (item.background) s.setSpan(BackgroundColorSpan(Color.argb(150, 0, 0, 0)), 0, s.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return s
    }

    /** Timed text overlay on the output timeline. */
    fun textOverlay(item: TextItem, frameHeight: Int): TextOverlay {
        val text = styledText(item, frameHeight)
        val visible = StaticOverlaySettings.Builder().setBackgroundFrameAnchor(item.x, item.y).build()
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
