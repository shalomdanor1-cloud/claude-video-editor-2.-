@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.claude.videoeditor.engine

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.opengl.GLES20
import androidx.media3.common.C
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * Everything the per-clip GPU pass needs. Times are in µs of the clip's OUTPUT duration.
 * outW/outH = 0 means "preview mode": output = cropped/rotated content size, no layout/background/time effects.
 */
internal data class ClipRenderSpec(
    val outW: Int = 0,
    val outH: Int = 0,
    val rotation: Int = 0,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    val cropL: Float = 0f, val cropT: Float = 0f, val cropR: Float = 0f, val cropB: Float = 0f,
    val fill: Boolean = true,
    val bgMode: Int = BG_COLOR,
    val bgColor: Int = Color.BLACK,
    val grade: Grade,
    val kenBurns: String = "none",
    val durationUs: Long = 0,
    val transition: String = "none",
    val transitionUs: Long = 0,
    val prev: ClipRenderSpec? = null,
    /** Called once on the GL thread when the transition starts; returns a NEW bitmap (display orientation) of the previous clip's last frame. */
    val prevFrame: (() -> Bitmap?)? = null,
) {
    val isPreview get() = outW <= 0 || outH <= 0
    val hasGeometry get() = rotation % 360 != 0 || flipH || flipV || cropL > 0f || cropT > 0f || cropR > 0f || cropB > 0f

    companion object {
        const val BG_COLOR = 0
        const val BG_BLUR = 1

        fun transitionCode(t: String): Int = when (t) {
            "fade" -> 1; "dissolve" -> 2; "slide_left" -> 3; "slide_right" -> 4; "slide_up" -> 5
            "zoom" -> 6; "wipe" -> 7; "blur" -> 8; "flash" -> 9; else -> 0
        }
    }
}

/**
 * Single-pass (plus a tiny blur pre-pass) clip renderer: rotation, flip, crop, fit/fill layout with
 * colour/blurred background, Ken Burns, colour grade, vignette, grain and in-transitions over a frozen
 * last frame of the previous clip. Used for both export and live preview.
 */
internal class ClipRenderEffect(val spec: ClipRenderSpec) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = ClipRenderProgram(spec, useHdr)

    override fun isNoOp(inputWidth: Int, inputHeight: Int): Boolean =
        spec.isPreview && !spec.hasGeometry && spec.grade.isIdentity
}

private class ClipRenderProgram(private val spec: ClipRenderSpec, useHdr: Boolean) :
    BaseGlShaderProgram(useHdr, /* texturePoolCapacity= */ 1) {

    private var mainProg = 0
    private var bgProg = 0
    private val quad: FloatBuffer = GlUtil.createBuffer(GlUtil.getNormalizedCoordinateBounds())

    private var inW = 0; private var inH = 0
    private var outW = 0; private var outH = 0

    private var bgTex = 0; private var bgFbo = 0; private var bgW = 0; private var bgH = 0
    private var prevTex = 0; private var prevFbo = 0
    private var prevState = 0 // 0 not loaded, 1 ready, 2 failed / released
    private var firstPts = C.TIME_UNSET
    private val transCode = ClipRenderSpec.transitionCode(spec.transition)

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        inW = inputWidth; inH = inputHeight
        if (spec.isPreview) {
            val (cw, ch) = contentSize(spec, inW, inH)
            outW = max(2, (cw.toInt() / 2) * 2); outH = max(2, (ch.toInt() / 2) * 2)
        } else {
            outW = spec.outW; outH = spec.outH
        }
        try {
            if (mainProg == 0) mainProg = buildProgram(VERTEX, FRAGMENT_MAIN)
            if (bgProg == 0) bgProg = buildProgram(VERTEX, FRAGMENT_BG)
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
        return Size(outW, outH)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            if (firstPts == C.TIME_UNSET || presentationTimeUs < firstPts) firstPts = presentationTimeUs
            val local = presentationTimeUs - firstPts
            val progress = if (transCode != 0 && spec.transitionUs > 0) (local.toFloat() / spec.transitionUs).coerceIn(0f, 1f) else 1f
            val needPrev = !spec.isPreview && transCode != 0 && progress < 1f

            val fb = IntArray(1); GLES20.glGetIntegerv(GLES20.GL_FRAMEBUFFER_BINDING, fb, 0)
            val vp = IntArray(4); GLES20.glGetIntegerv(GLES20.GL_VIEWPORT, vp, 0)
            var touched = false

            if (needPrev && prevState == 0) { renderPrev(); touched = true }
            if (!spec.isPreview && spec.bgMode == ClipRenderSpec.BG_BLUR) {
                renderBg(inputTexId, inW, inH, spec, flipY = false); touched = true
            }
            if (touched) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fb[0])
                GLES20.glViewport(vp[0], vp[1], vp[2], vp[3])
            }

            GLES20.glUseProgram(mainProg)
            GLES20.glDisable(GLES20.GL_BLEND)
            setClipUniforms(mainProg, spec, inW, inH, flipY = false, localUs = local)
            bindTex(mainProg, "uTex", inputTexId, 0)
            bindTex(mainProg, "uBg", if (bgTex != 0) bgTex else inputTexId, 1)
            val hasPrev = needPrev && prevState == 1
            bindTex(mainProg, "uPrev", if (hasPrev) prevTex else inputTexId, 2)
            u1i(mainProg, "uTrans", if (needPrev) transCode else 0)
            u1f(mainProg, "uProg", smooth(progress))
            u1f(mainProg, "uHasPrev", if (hasPrev) 1f else 0f)
            u1f(mainProg, "uSeed", ((presentationTimeUs / 33_333L) % 97L).toFloat())
            drawQuad(mainProg)
            GlUtil.checkGlError()

            if (!needPrev && prevState == 1) releasePrev()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        } catch (e: RuntimeException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    // ------------------------------------------------------------------ passes

    private fun renderPrev() {
        val ps = spec.prev
        val bmp0 = try { spec.prevFrame?.invoke() } catch (_: Throwable) { null }
        if (ps == null || bmp0 == null || bmp0.width < 2 || bmp0.height < 2) { prevState = 2; return }
        val bmp = if (bmp0.config != Bitmap.Config.ARGB_8888) bmp0.copy(Bitmap.Config.ARGB_8888, false).also { bmp0.recycle() } else bmp0
        var srcTex = 0
        try {
            srcTex = GlUtil.createTexture(bmp)
            prevTex = GlUtil.createTexture(outW, outH, false)
            prevFbo = GlUtil.createFboForTexture(prevTex)
            if (ps.bgMode == ClipRenderSpec.BG_BLUR) renderBg(srcTex, bmp.width, bmp.height, ps, flipY = true)
            GlUtil.focusFramebufferUsingCurrentContext(prevFbo, outW, outH)
            GlUtil.clearFocusedBuffers()
            GLES20.glUseProgram(mainProg)
            setClipUniforms(mainProg, ps, bmp.width, bmp.height, flipY = true, localUs = ps.durationUs)
            bindTex(mainProg, "uTex", srcTex, 0)
            bindTex(mainProg, "uBg", if (bgTex != 0) bgTex else srcTex, 1)
            bindTex(mainProg, "uPrev", srcTex, 2)
            u1i(mainProg, "uTrans", 0); u1f(mainProg, "uProg", 1f); u1f(mainProg, "uHasPrev", 0f); u1f(mainProg, "uSeed", 0f)
            drawQuad(mainProg)
            GlUtil.checkGlError()
            prevState = 1
        } catch (e: Exception) {
            prevState = 2
        } finally {
            if (srcTex != 0) try { GlUtil.deleteTexture(srcTex) } catch (_: Exception) {}
            bmp.recycle()
        }
    }

    private fun releasePrev() {
        try {
            if (prevFbo != 0) GlUtil.deleteFbo(prevFbo)
            if (prevTex != 0) GlUtil.deleteTexture(prevTex)
        } catch (_: Exception) {}
        prevFbo = 0; prevTex = 0; prevState = 2
    }

    /** Renders a small cover-scaled copy of the source into [bgTex] (sampled with a blur kernel later). */
    private fun renderBg(srcTex: Int, w: Int, h: Int, s: ClipRenderSpec, flipY: Boolean) {
        if (bgTex == 0) {
            bgW = (outW / 10).coerceIn(16, 216); bgH = max(16, (bgW.toLong() * outH / max(1, outW)).toInt())
            bgTex = GlUtil.createTexture(bgW, bgH, false)
            bgFbo = GlUtil.createFboForTexture(bgTex)
        }
        GlUtil.focusFramebufferUsingCurrentContext(bgFbo, bgW, bgH)
        GLES20.glUseProgram(bgProg)
        val (cw, ch) = contentSize(s, w, h)
        val cover = layoutScale(cw / ch, outW.toFloat() / outH, fill = true)
        GLES20.glUniformMatrix3fv(loc(bgProg, "uGeo"), 1, false, geometry(s, flipY), 0)
        GLES20.glUniform2f(loc(bgProg, "uScale"), cover[0], cover[1])
        GLES20.glUniform2f(loc(bgProg, "uStep"), 0.5f / bgW / cover[0], 0.5f / bgH / cover[1])
        bindTex(bgProg, "uTex", srcTex, 0)
        drawQuad(bgProg)
    }

    private fun setClipUniforms(prog: Int, s: ClipRenderSpec, w: Int, h: Int, flipY: Boolean, localUs: Long) {
        val (cw, ch) = contentSize(s, w, h)
        val scale: FloatArray
        val center = floatArrayOf(0.5f, 0.5f)
        if (s.isPreview) {
            scale = floatArrayOf(1f, 1f)
        } else {
            scale = layoutScale(cw / ch, s.outW.toFloat() / s.outH, s.fill)
            val t = if (s.durationUs > 0) (localUs.toFloat() / s.durationUs).coerceIn(0f, 1f) else 0f
            val e = smooth(t)
            var z = 1f
            when (s.kenBurns) {
                "zoom_in" -> z = 1f + 0.25f * e
                "zoom_out" -> z = 1.25f - 0.25f * e
                "pan_left", "pan_right" -> {
                    z = 1.18f
                    val m = (1f - 1f / z) / 2f
                    center[0] = if (s.kenBurns == "pan_left") 0.5f + m * (1f - 2f * e) else 0.5f - m * (1f - 2f * e)
                }
            }
            scale[0] *= z; scale[1] *= z
        }
        GLES20.glUniformMatrix3fv(loc(prog, "uGeo"), 1, false, geometry(s, flipY), 0)
        GLES20.glUniform2f(loc(prog, "uScale"), scale[0], scale[1])
        GLES20.glUniform2f(loc(prog, "uCenter"), center[0], center[1])
        u1i(prog, "uBgMode", if (s.isPreview) 0 else s.bgMode)
        val c = s.bgColor
        GLES20.glUniform3f(loc(prog, "uBgColor"), Color.red(c) / 255f, Color.green(c) / 255f, Color.blue(c) / 255f)
        GLES20.glUniform2f(loc(prog, "uBgTexel"), if (bgW > 0) 1.5f / bgW else 0f, if (bgH > 0) 1.5f / bgH else 0f)
        val g = s.grade
        GLES20.glUniformMatrix3fv(loc(prog, "uM1"), 1, false, g.filter.columnMajor(), 0)
        GLES20.glUniform3fv(loc(prog, "uO1"), 1, g.filter.o, 0)
        GLES20.glUniform3fv(loc(prog, "uShadow"), 1, g.shadowTint, 0)
        GLES20.glUniform3fv(loc(prog, "uHigh"), 1, g.highlightTint, 0)
        GLES20.glUniformMatrix3fv(loc(prog, "uM2"), 1, false, g.user.columnMajor(), 0)
        GLES20.glUniform3fv(loc(prog, "uO2"), 1, g.user.o, 0)
        u1f(prog, "uVignette", g.vignette)
        u1f(prog, "uGrain", g.grain)
        val ow = if (s.isPreview) outW else s.outW
        val oh = if (s.isPreview) outH else s.outH
        GLES20.glUniform2f(loc(prog, "uOutSize"), ow.toFloat(), oh.toFloat())
    }

    // ------------------------------------------------------------------ GL helpers

    private fun loc(p: Int, n: String) = GLES20.glGetUniformLocation(p, n)
    private fun u1f(p: Int, n: String, v: Float) { val l = loc(p, n); if (l >= 0) GLES20.glUniform1f(l, v) }
    private fun u1i(p: Int, n: String, v: Int) { val l = loc(p, n); if (l >= 0) GLES20.glUniform1i(l, v) }

    private fun bindTex(p: Int, n: String, tex: Int, unit: Int) {
        val l = loc(p, n)
        if (l < 0) return
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit)
        GlUtil.bindTexture(GLES20.GL_TEXTURE_2D, tex, GLES20.GL_LINEAR)
        GLES20.glUniform1i(l, unit)
    }

    private fun drawQuad(p: Int) {
        val a = GLES20.glGetAttribLocation(p, "aPos")
        GLES20.glEnableVertexAttribArray(a)
        quad.position(0)
        GLES20.glVertexAttribPointer(a, 4, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(a)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
    }

    override fun release() {
        super.release()
        try {
            if (mainProg != 0) GLES20.glDeleteProgram(mainProg)
            if (bgProg != 0) GLES20.glDeleteProgram(bgProg)
            if (bgFbo != 0) GlUtil.deleteFbo(bgFbo)
            if (bgTex != 0) GlUtil.deleteTexture(bgTex)
        } catch (_: Exception) {}
        releasePrev()
        mainProg = 0; bgProg = 0; bgFbo = 0; bgTex = 0
    }

    companion object {
        fun smooth(t: Float): Float { val x = t.coerceIn(0f, 1f); return x * x * (3f - 2f * x) }

        /** Cropped content size in display orientation. */
        fun contentSize(s: ClipRenderSpec, w: Int, h: Int): Pair<Float, Float> {
            val rot = ((s.rotation % 360) + 360) % 360
            val rw = if (rot == 90 || rot == 270) h else w
            val rh = if (rot == 90 || rot == 270) w else h
            val cw = rw * (1f - s.cropL - s.cropR).coerceIn(0.05f, 1f)
            val ch = rh * (1f - s.cropT - s.cropB).coerceIn(0.05f, 1f)
            return max(1f, cw) to max(1f, ch)
        }

        /** Size of the content rect in output-normalised units for fit (contain) or fill (cover). */
        fun layoutScale(contentAspect: Float, outAspect: Float, fill: Boolean): FloatArray {
            val wider = contentAspect > outAspect
            return if (wider != fill) floatArrayOf(1f, outAspect / contentAspect)
            else floatArrayOf(contentAspect / outAspect, 1f)
        }

        private fun mul(a: FloatArray, b: FloatArray): FloatArray { // row-major 3x3: a*b
            val r = FloatArray(9)
            for (i in 0..2) for (j in 0..2) { var s = 0f; for (k in 0..2) s += a[i * 3 + k] * b[k * 3 + j]; r[i * 3 + j] = s }
            return r
        }

        /** Column-major mat3 mapping cropped-content coords (0..1, y up) to input texture uv. */
        fun geometry(s: ClipRenderSpec, flipY: Boolean): FloatArray {
            val cl = s.cropL.coerceIn(0f, 0.95f); val cr = s.cropR.coerceIn(0f, 0.95f)
            val ct = s.cropT.coerceIn(0f, 0.95f); val cb = s.cropB.coerceIn(0f, 0.95f)
            val sx = (1f - cl - cr).coerceAtLeast(0.05f); val sy = (1f - ct - cb).coerceAtLeast(0.05f)
            var m = floatArrayOf(sx, 0f, cl, 0f, sy, cb, 0f, 0f, 1f)
            if (s.flipH) m = mul(floatArrayOf(-1f, 0f, 1f, 0f, 1f, 0f, 0f, 0f, 1f), m)
            if (s.flipV) m = mul(floatArrayOf(1f, 0f, 0f, 0f, -1f, 1f, 0f, 0f, 1f), m)
            val rot = ((s.rotation % 360) + 360) % 360
            val r = when (rot) {
                90 -> floatArrayOf(0f, -1f, 1f, 1f, 0f, 0f, 0f, 0f, 1f)
                180 -> floatArrayOf(-1f, 0f, 1f, 0f, -1f, 1f, 0f, 0f, 1f)
                270 -> floatArrayOf(0f, 1f, 0f, -1f, 0f, 1f, 0f, 0f, 1f)
                else -> null
            }
            if (r != null) m = mul(r, m)
            if (flipY) m = mul(floatArrayOf(1f, 0f, 0f, 0f, -1f, 1f, 0f, 0f, 1f), m)
            return floatArrayOf(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8])
        }

        private fun compile(type: Int, src: String): Int {
            val sh = GLES20.glCreateShader(type)
            GLES20.glShaderSource(sh, src)
            GLES20.glCompileShader(sh)
            val ok = IntArray(1); GLES20.glGetShaderiv(sh, GLES20.GL_COMPILE_STATUS, ok, 0)
            if (ok[0] == 0) {
                val log = GLES20.glGetShaderInfoLog(sh)
                GLES20.glDeleteShader(sh)
                throw GlUtil.GlException("Shader compile failed: $log")
            }
            return sh
        }

        fun buildProgram(vs: String, fs: String): Int {
            val v = compile(GLES20.GL_VERTEX_SHADER, vs)
            val f = compile(GLES20.GL_FRAGMENT_SHADER, fs)
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, v); GLES20.glAttachShader(p, f)
            GLES20.glLinkProgram(p)
            val ok = IntArray(1); GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
            GLES20.glDeleteShader(v); GLES20.glDeleteShader(f)
            if (ok[0] == 0) {
                val log = GLES20.glGetProgramInfoLog(p)
                GLES20.glDeleteProgram(p)
                throw GlUtil.GlException("Program link failed: $log")
            }
            return p
        }

        const val VERTEX = """
attribute vec4 aPos;
varying vec2 vUv;
void main() {
  gl_Position = aPos;
  vUv = aPos.xy * 0.5 + 0.5;
}
"""

        const val FRAGMENT_BG = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
varying vec2 vUv;
uniform sampler2D uTex;
uniform mat3 uGeo;
uniform vec2 uScale;
uniform vec2 uStep;
vec3 s(vec2 c) { return texture2D(uTex, (uGeo * vec3(clamp(c, 0.0, 1.0), 1.0)).xy).rgb; }
void main() {
  vec2 c = (vUv - 0.5) / uScale + 0.5;
  vec3 a = s(c + vec2(-uStep.x, -uStep.y)) + s(c + vec2(uStep.x, -uStep.y))
         + s(c + vec2(-uStep.x, uStep.y)) + s(c + vec2(uStep.x, uStep.y));
  gl_FragColor = vec4(a * 0.25, 1.0);
}
"""

        const val FRAGMENT_MAIN = """
#ifdef GL_FRAGMENT_PRECISION_HIGH
precision highp float;
#else
precision mediump float;
#endif
varying vec2 vUv;
uniform sampler2D uTex;
uniform sampler2D uBg;
uniform sampler2D uPrev;
uniform mat3 uGeo;
uniform vec2 uScale;
uniform vec2 uCenter;
uniform int uBgMode;
uniform vec3 uBgColor;
uniform vec2 uBgTexel;
uniform mat3 uM1;
uniform vec3 uO1;
uniform vec3 uShadow;
uniform vec3 uHigh;
uniform mat3 uM2;
uniform vec3 uO2;
uniform float uVignette;
uniform float uGrain;
uniform float uSeed;
uniform vec2 uOutSize;
uniform int uTrans;
uniform float uProg;
uniform float uHasPrev;

vec3 grade(vec3 c) {
  c = uM1 * c + uO1;
  float l = dot(clamp(c, 0.0, 1.0), vec3(0.2126, 0.7152, 0.0722));
  c += uShadow * (1.0 - smoothstep(0.0, 0.55, l)) + uHigh * smoothstep(0.45, 1.0, l);
  return uM2 * c + uO2;
}

float vig(vec2 p) {
  if (uVignette <= 0.0) return 1.0;
  vec2 d = (p - 0.5) * vec2(uOutSize.x / max(uOutSize.y, 1.0), 1.0);
  float r = length(d) / length(vec2(0.5 * uOutSize.x / max(uOutSize.y, 1.0), 0.5));
  return 1.0 - uVignette * 0.75 * smoothstep(0.45, 1.05, r);
}

vec3 blurBg(vec2 p) {
  vec2 t = uBgTexel;
  vec3 s = texture2D(uBg, p).rgb * 4.0;
  s += (texture2D(uBg, p + vec2(t.x, 0.0)).rgb + texture2D(uBg, p - vec2(t.x, 0.0)).rgb
      + texture2D(uBg, p + vec2(0.0, t.y)).rgb + texture2D(uBg, p - vec2(0.0, t.y)).rgb) * 2.0;
  s += texture2D(uBg, p + t).rgb + texture2D(uBg, p - t).rgb
     + texture2D(uBg, p + vec2(t.x, -t.y)).rgb + texture2D(uBg, p + vec2(-t.x, t.y)).rgb;
  return s / 16.0;
}

vec3 tex(vec2 uv, float r) {
  if (r <= 0.0) return texture2D(uTex, uv).rgb;
  vec3 s = texture2D(uTex, uv).rgb * 0.2;
  s += (texture2D(uTex, uv + vec2(r, 0.0)).rgb + texture2D(uTex, uv - vec2(r, 0.0)).rgb
      + texture2D(uTex, uv + vec2(0.0, r)).rgb + texture2D(uTex, uv - vec2(0.0, r)).rgb) * 0.12;
  vec2 q = vec2(r, r) * 0.6;
  s += (texture2D(uTex, uv + q).rgb + texture2D(uTex, uv - q).rgb
      + texture2D(uTex, uv + vec2(q.x, -q.y)).rgb + texture2D(uTex, uv + vec2(-q.x, q.y)).rgb) * 0.08;
  return s;
}

vec3 renderCur(vec2 p, float r) {
  vec2 c = (p - 0.5) / uScale + uCenter;
  vec3 col;
  if (c.x < 0.0 || c.x > 1.0 || c.y < 0.0 || c.y > 1.0) {
    if (uBgMode == 1) col = grade(blurBg(clamp(p, 0.0, 1.0))) * 0.8;
    else return uBgColor;
  } else {
    col = grade(tex((uGeo * vec3(c, 1.0)).xy, r));
  }
  return col * vig(p);
}

vec3 prevAt(vec2 p) {
  if (uHasPrev < 0.5) return vec3(0.0);
  return texture2D(uPrev, clamp(p, 0.0, 1.0)).rgb;
}

vec3 prevBlur(vec2 p, float r) {
  if (uHasPrev < 0.5) return vec3(0.0);
  vec3 s = prevAt(p) * 0.2;
  s += (prevAt(p + vec2(r, 0.0)) + prevAt(p - vec2(r, 0.0)) + prevAt(p + vec2(0.0, r)) + prevAt(p - vec2(0.0, r))) * 0.12;
  vec2 q = vec2(r, r) * 0.6;
  s += (prevAt(p + q) + prevAt(p - q) + prevAt(p + vec2(q.x, -q.y)) + prevAt(p + vec2(-q.x, q.y))) * 0.08;
  return s;
}

void main() {
  vec2 p = vUv;
  float e = uProg;
  vec3 col;
  if (uTrans == 0 || e >= 1.0) {
    col = renderCur(p, 0.0);
  } else if (uTrans == 1) {
    col = e < 0.5 ? prevAt(p) * (1.0 - 2.0 * e) : renderCur(p, 0.0) * (2.0 * e - 1.0);
  } else if (uTrans == 2) {
    col = mix(prevAt(p), renderCur(p, 0.0), e);
  } else if (uTrans == 3) {
    float edge = 1.0 - e;
    col = p.x >= edge ? renderCur(vec2(p.x - edge, p.y), 0.0) : prevAt(vec2(p.x + e, p.y));
  } else if (uTrans == 4) {
    col = p.x <= e ? renderCur(vec2(p.x + 1.0 - e, p.y), 0.0) : prevAt(vec2(p.x - e, p.y));
  } else if (uTrans == 5) {
    col = p.y <= e ? renderCur(vec2(p.x, p.y + 1.0 - e), 0.0) : prevAt(vec2(p.x, p.y - e));
  } else if (uTrans == 6) {
    vec3 a = prevAt((p - 0.5) / (1.0 + 0.6 * e) + 0.5);
    vec3 b = renderCur((p - 0.5) / (1.25 - 0.25 * e) + 0.5, 0.0);
    col = mix(a, b, smoothstep(0.15, 0.85, e));
  } else if (uTrans == 7) {
    float x = p.x * 0.85 + (1.0 - p.y) * 0.15;
    float m = smoothstep(e * 1.2 - 0.12, e * 1.2 - 0.02, x);
    col = mix(renderCur(p, 0.0), prevAt(p), m);
  } else if (uTrans == 8) {
    float k = 1.0 - abs(2.0 * e - 1.0);
    float r = 0.03 * k;
    col = mix(prevBlur(p, r * 1.3), renderCur(p, r), smoothstep(0.35, 0.65, e));
  } else {
    float f = e < 0.35 ? e / 0.35 : 1.0 - (e - 0.35) / 0.65;
    vec3 base = e < 0.35 ? prevAt(p) : renderCur(p, 0.0);
    f = clamp(f, 0.0, 1.0);
    col = mix(base, vec3(1.0), f * f * (3.0 - 2.0 * f));
  }
  if (uGrain > 0.0) {
    float n = fract(sin(dot(floor(p * uOutSize) + uSeed, vec2(12.9898, 78.233))) * 43758.5453);
    col += (n - 0.5) * uGrain;
  }
  gl_FragColor = vec4(clamp(col, 0.0, 1.0), 1.0);
}
"""
    }
}
