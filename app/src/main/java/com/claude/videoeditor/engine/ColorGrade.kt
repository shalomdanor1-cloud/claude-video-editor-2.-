package com.claude.videoeditor.engine

import com.claude.videoeditor.model.Clip

/**
 * Colour pipeline used by both export and preview (see [ClipRenderEffect]):
 *
 *   rgb -> filter affine (3x3 + offset) -> split-tone (shadow/highlight tints) -> user affine
 *       (contrast, brightness, saturation, warmth) -> vignette -> grain
 *
 * Filter strength blends every filter component linearly with identity, so 0 = original and 1 = full look.
 */
internal class Affine(val m: FloatArray = floatArrayOf(1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f), val o: FloatArray = FloatArray(3)) {
    /** this followed by [b]: x -> b(this(x)). Matrices are row-major. */
    fun then(b: Affine): Affine {
        val r = FloatArray(9)
        for (i in 0..2) for (j in 0..2) {
            var s = 0f
            for (k in 0..2) s += b.m[i * 3 + k] * m[k * 3 + j]
            r[i * 3 + j] = s
        }
        val off = FloatArray(3)
        for (i in 0..2) {
            var s = b.o[i]
            for (k in 0..2) s += b.m[i * 3 + k] * o[k]
            off[i] = s
        }
        return Affine(r, off)
    }

    fun blend(strength: Float): Affine {
        val id = IDENTITY
        return Affine(FloatArray(9) { id.m[it] + (m[it] - id.m[it]) * strength }, FloatArray(3) { o[it] * strength })
    }

    val isIdentity: Boolean get() = (0..8).all { kotlin.math.abs(m[it] - IDENTITY.m[it]) < 1e-4f } && o.all { kotlin.math.abs(it) < 1e-4f }

    /** Column-major 3x3 for glUniformMatrix3fv(transpose=false). */
    fun columnMajor(): FloatArray = floatArrayOf(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8])

    companion object {
        val IDENTITY = Affine()
        private const val LR = 0.2126f; private const val LG = 0.7152f; private const val LB = 0.0722f
        fun gray() = Affine(floatArrayOf(LR, LG, LB, LR, LG, LB, LR, LG, LB))
        fun sat(k: Float) = Affine(FloatArray(9) { i ->
            val row = i / 3; val col = i % 3
            val l = when (col) { 0 -> LR; 1 -> LG; else -> LB }
            (1 - k) * l + if (row == col) k else 0f
        })
        fun contrast(k: Float, pivot: Float = 0.5f) = Affine(floatArrayOf(k, 0f, 0f, 0f, k, 0f, 0f, 0f, k), FloatArray(3) { pivot * (1 - k) })
        fun bright(b: Float) = Affine(o = floatArrayOf(b, b, b))
        fun scale(r: Float, g: Float, b: Float) = Affine(floatArrayOf(r, 0f, 0f, 0f, g, 0f, 0f, 0f, b))
        fun lift(l: Float) = Affine(floatArrayOf(1 - l, 0f, 0f, 0f, 1 - l, 0f, 0f, 0f, 1 - l), floatArrayOf(l, l, l))
        fun invert() = Affine(floatArrayOf(-1f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, -1f), floatArrayOf(1f, 1f, 1f))
        fun sepia(amount: Float = 1f) = Affine(floatArrayOf(
            0.393f, 0.769f, 0.189f,
            0.349f, 0.686f, 0.168f,
            0.272f, 0.534f, 0.131f,
        )).blend(amount)
    }
}

/** A complete, strength-applied grade ready to upload as shader uniforms. */
internal data class Grade(
    val filter: Affine,
    val shadowTint: FloatArray,
    val highlightTint: FloatArray,
    val user: Affine,
    val vignette: Float,
    val grain: Float,
) {
    val isIdentity: Boolean
        get() = filter.isIdentity && user.isIdentity && vignette <= 0.001f && grain <= 0.001f &&
            shadowTint.all { it == 0f } && highlightTint.all { it == 0f }
}

internal object Looks {
    private class Look(val affine: Affine, val shadow: FloatArray = FloatArray(3), val high: FloatArray = FloatArray(3), val vignette: Float = 0f, val grain: Float = 0f)

    private fun chain(vararg a: Affine): Affine = a.fold(Affine.IDENTITY) { acc, x -> acc.then(x) }
    private fun v(r: Float, g: Float, b: Float) = floatArrayOf(r, g, b)

    private val LOOKS: Map<String, Look> = mapOf(
        "vivid" to Look(chain(Affine.sat(1.38f), Affine.contrast(1.1f))),
        "cinematic" to Look(chain(Affine.contrast(1.12f), Affine.sat(0.88f), Affine.scale(1.02f, 1f, 1.03f)),
            shadow = v(-0.03f, 0.012f, 0.05f), high = v(0.05f, 0.02f, -0.03f), vignette = 0.25f),
        "teal_orange" to Look(chain(Affine.sat(1.12f), Affine.contrast(1.08f)),
            shadow = v(-0.07f, 0.025f, 0.08f), high = v(0.09f, 0.03f, -0.07f)),
        "warm" to Look(chain(Affine.scale(1.1f, 1.02f, 0.87f), Affine.bright(0.01f))),
        "cool" to Look(chain(Affine.scale(0.9f, 1f, 1.1f))),
        "golden" to Look(chain(Affine.scale(1.12f, 1.04f, 0.82f), Affine.sat(1.1f), Affine.lift(0.02f)),
            high = v(0.05f, 0.03f, -0.02f), vignette = 0.15f),
        "film" to Look(chain(Affine.lift(0.06f), Affine.contrast(0.93f), Affine.sat(0.85f)),
            shadow = v(0f, 0.03f, 0.02f), high = v(0.03f, 0.02f, 0f), vignette = 0.2f, grain = 0.05f),
        "vintage" to Look(chain(Affine.sepia(0.4f), Affine.lift(0.07f), Affine.contrast(0.9f), Affine.sat(0.8f)),
            high = v(0.03f, 0.015f, -0.02f), vignette = 0.35f, grain = 0.06f),
        "fade" to Look(chain(Affine.lift(0.1f), Affine.contrast(0.86f), Affine.sat(0.8f))),
        "sepia" to Look(Affine.sepia()),
        "bw" to Look(chain(Affine.gray(), Affine.contrast(1.08f))),
        "noir" to Look(chain(Affine.gray(), Affine.contrast(1.45f), Affine.bright(-0.03f)), vignette = 0.45f, grain = 0.03f),
        "dramatic" to Look(chain(Affine.contrast(1.3f), Affine.sat(0.8f), Affine.bright(-0.02f)), vignette = 0.4f),
        "pastel" to Look(chain(Affine.sat(0.65f), Affine.lift(0.08f), Affine.contrast(0.88f), Affine.scale(1.03f, 1f, 1.04f))),
        "cyberpunk" to Look(chain(Affine.scale(1.1f, 0.86f, 1.2f), Affine.sat(1.3f), Affine.contrast(1.15f)),
            shadow = v(0.05f, -0.02f, 0.1f), high = v(-0.04f, 0.06f, 0.08f), vignette = 0.2f),
        "invert" to Look(Affine.invert()),
    )

    fun grade(clip: Clip): Grade {
        val s = clip.filterStrength.coerceIn(0f, 1f)
        val look = LOOKS[clip.filter]
        val filter = look?.affine?.blend(s) ?: Affine.IDENTITY
        val shadow = look?.shadow?.map { it * s }?.toFloatArray() ?: FloatArray(3)
        val high = look?.high?.map { it * s }?.toFloatArray() ?: FloatArray(3)
        // user adjustments
        var user = Affine.IDENTITY
        val c = clip.contrast.coerceIn(-1f, 1f)
        if (c != 0f) user = user.then(Affine.contrast(if (c > 0) 1f + 1.2f * c else 1f + 0.85f * c))
        val b = clip.brightness.coerceIn(-1f, 1f)
        if (b != 0f) user = user.then(Affine.bright(b * 0.4f))
        val sat = clip.saturation.coerceIn(-100f, 100f)
        if (sat != 0f) user = user.then(Affine.sat(1f + sat / 100f))
        val w = clip.warmth.coerceIn(-1f, 1f)
        if (w != 0f) user = user.then(Affine.scale(1f + 0.14f * w, 1f + 0.03f * w, 1f - 0.16f * w))
        val vig = (clip.vignette.coerceIn(0f, 1f) + (look?.vignette ?: 0f) * s).coerceAtMost(1f)
        return Grade(filter, shadow, high, user, vig, (look?.grain ?: 0f) * s)
    }
}
