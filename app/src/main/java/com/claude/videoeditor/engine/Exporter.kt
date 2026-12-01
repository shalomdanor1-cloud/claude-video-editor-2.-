@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class, androidx.media3.common.util.ExperimentalApi::class)

package com.claude.videoeditor.engine

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.media3.common.C
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.OverlaySettings
import androidx.media3.common.SpeedParameters
import androidx.media3.common.VideoCompositorSettings
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.SpeedProvider
import androidx.media3.common.util.Size
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.effect.Crop
import androidx.media3.effect.Presentation
import androidx.media3.effect.RgbMatrix
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.effect.StaticOverlaySettings
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.claude.videoeditor.model.AudioItem
import com.claude.videoeditor.model.Clip
import com.claude.videoeditor.model.Overlay
import com.claude.videoeditor.model.Project
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Renders a [Project] to an MP4 (H.264 + AAC) in the gallery (Movies/ClaudeEditor).
 *
 * Pipeline (Media3 Transformer 1.11):
 *  - main sequence: every clip/image with a [ClipRenderEffect] (crop/rotate/flip, fit/fill + background, Ken Burns,
 *    colour grade, vignette, in-transition over the previous clip's frozen last frame), speed with pitch
 *    preservation, gain envelope (volume, fades, denoise);
 *  - one audio sequence per [AudioItem] positioned with gaps, looped by repetition, with fades and ducking;
 *  - picture-in-picture videos as extra video sequences composited by the VideoCompositor (a transparent
 *    "clock" image sequence drives output timing so PiP layers can sit above the main video);
 *  - composition effects: texts/captions/stickers/images as timed GPU overlays, global fade in/out.
 * If an export fails it is retried once in "safe mode": stock Media3 effects only (no custom shader,
 * transitions, Ken Burns or PiP), ≤1080p, auto bitrate.
 */
class Exporter(private val context: Context) {

    private val app = context.applicationContext
    private var transformer: Transformer? = null
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var cancelled = false
    @Volatile private var running = false

    /** Information about the last export (for diagnostics/UI). */
    @Volatile var lastWarnings: List<String> = emptyList()
        private set

    // ============================================================================ public API

    /** Builds the Media3 composition for [project] (call off the main thread: probes media). */
    fun buildComposition(project: Project): Composition = buildPlan(project, safe = false).composition

    /**
     * Exports asynchronously. [onProgress] 0..100 and [onDone] (gallery Uri or Hebrew error message) are
     * called on the main thread. [onDone] is not called after [cancel].
     */
    fun export(
        project: Project,
        onProgress: (Int) -> Unit,
        onDone: (Uri?, String?) -> Unit,
    ) {
        if (running) { handler.post { onDone(null, "ייצוא אחר כבר מתבצע") }; return }
        cancelled = false
        running = true
        val main: (() -> Unit) -> Unit = { r -> handler.post { if (!cancelled) r() } }
        if (project.clips.isEmpty()) { running = false; handler.post { onDone(null, "אין קליפים בפרויקט לייצוא") }; return }
        val free = try { app.cacheDir.usableSpace } catch (_: Exception) { Long.MAX_VALUE }
        if (free < 150L * 1024 * 1024) { running = false; handler.post { onDone(null, "אין מספיק מקום פנוי במכשיר לייצוא") }; return }
        main { onProgress(0) }
        attempt(project, safe = false, onProgress, onDone)
    }

    fun cancel() {
        cancelled = true
        handler.post {
            try { transformer?.cancel() } catch (_: Exception) {}
            transformer = null
            running = false
        }
    }

    // ============================================================================ run

    private fun attempt(project: Project, safe: Boolean, onProgress: (Int) -> Unit, onDone: (Uri?, String?) -> Unit) {
        Thread({
            val plan = try {
                buildPlan(project, safe)
            } catch (e: Throwable) {
                if (!safe && !cancelled) { attempt(project, true, onProgress, onDone); return@Thread }
                handler.post { if (!cancelled) { running = false; onDone(null, "הכנת הייצוא נכשלה: ${e.message ?: e.javaClass.simpleName}") } }
                return@Thread
            }
            if (cancelled) return@Thread
            handler.post {
                if (cancelled) return@post
                onProgress(if (safe) 4 else 3)
                start(project, plan, safe, onProgress, onDone)
            }
        }, "exporter-prepare").start()
    }

    private fun start(project: Project, plan: Plan, safe: Boolean, onProgress: (Int) -> Unit, onDone: (Uri?, String?) -> Unit) {
        val out = File(app.cacheDir, "export_${System.currentTimeMillis()}.mp4")
        val (w, h) = plan.size
        val fps = plan.fps
        val bitrate = if (project.bitrateMbps > 0 && !safe) project.bitrateMbps * 1_000_000
        else (w.toLong() * h * fps * 0.11).toLong().coerceIn(2_000_000L, 80_000_000L).toInt()
        val encoderFactory = DefaultEncoderFactory.Builder(app)
            .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
            .setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(192_000).build())
            .setEnableFallback(true)
            .build()
        val maxDim = (max(w, h) * 1.5f).toInt().coerceIn(720, 4096)
        val bitmapLoader = DataSourceBitmapLoader.Builder(app).setMaximumOutputDimension(maxDim).build()
        val t = try {
            Transformer.Builder(app)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .setEncoderFactory(encoderFactory)
                .setAssetLoaderFactory(DefaultAssetLoaderFactory(app, bitmapLoader))
                .setLooper(Looper.getMainLooper())
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        transformer = null
                        if (cancelled) { out.delete(); return }
                        onProgress(99)
                        Thread({
                            val uri = try { saveToGallery(out, project.name) } catch (e: Exception) { null }
                            out.delete()
                            handler.post {
                                running = false
                                if (cancelled) return@post
                                if (uri != null) { onProgress(100); onDone(uri, null) } else onDone(null, "שמירה לגלריה נכשלה")
                            }
                        }, "exporter-save").start()
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        transformer = null
                        out.delete()
                        if (cancelled) return
                        if (!safe && plan.canFallback) { attempt(project, true, onProgress, onDone); return }
                        running = false
                        onDone(null, hebrewError(exportException))
                    }
                })
                .build()
        } catch (e: Exception) {
            running = false
            onDone(null, "יצירת המייצא נכשלה: ${e.message}")
            return
        }
        transformer = t
        try {
            t.start(plan.composition, out.absolutePath)
        } catch (e: Exception) {
            transformer = null
            if (!safe && plan.canFallback) { attempt(project, true, onProgress, onDone); return }
            running = false
            onDone(null, "הייצוא נכשל בהתחלה: ${e.message ?: e.javaClass.simpleName}")
            return
        }
        val holder = ProgressHolder()
        val base = if (safe) 4 else 3
        val poll = object : Runnable {
            override fun run() {
                val tr = transformer ?: return
                if (tr !== t) return
                if (tr.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgress((base + holder.progress * (98 - base) / 100).coerceIn(base, 98))
                }
                handler.postDelayed(this, 300)
            }
        }
        handler.post(poll)
    }

    private fun hebrewError(e: ExportException): String {
        val code = e.errorCode
        val detail = e.cause?.message ?: e.message ?: e.errorCodeName
        return when (code / 1000) {
            2 -> if (code == ExportException.ERROR_CODE_IO_FILE_NOT_FOUND || code == ExportException.ERROR_CODE_IO_NO_PERMISSION)
                "אחד מקובצי המקור לא נמצא או שאין הרשאה לקרוא אותו (ייתכן שנמחק מהגלריה)"
            else "שגיאת קריאה של קובץ מקור"
            3 -> "פענוח אחד הקבצים נכשל — ייתכן שהפורמט לא נתמך במכשיר"
            4 -> "המקודד של המכשיר לא תומך בהגדרות הייצוא. נסה איכות נמוכה יותר (1080p) או קצב פריימים 30"
            5 -> "עיבוד הווידאו נכשל ($detail)"
            6 -> "עיבוד השמע נכשל ($detail)"
            7 -> "כתיבת הקובץ נכשלה (ייתכן שאין מספיק מקום)"
            else -> "הייצוא נכשל: $detail"
        }
    }

    private fun saveToGallery(file: File, name: String): Uri? {
        val resolver = app.contentResolver
        val safeName = name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(40).ifBlank { "Claude" }
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "${safeName}_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/ClaudeEditor")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        try {
            resolver.openOutputStream(uri)?.use { os -> file.inputStream().use { it.copyTo(os, 1 shl 16) } } ?: throw IllegalStateException()
            values.clear()
            values.put(MediaStore.Video.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri
        } catch (e: Exception) {
            try { resolver.delete(uri, null, null) } catch (_: Exception) {}
            return null
        }
    }

    // ============================================================================ plan

    private class Plan(
        val composition: Composition,
        val size: Pair<Int, Int>,
        val fps: Int,
        val canFallback: Boolean,
    )

    private class ConstantSpeed(private val speed: Float) : SpeedProvider {
        override fun getSpeed(timeUs: Long): Float = speed
        override fun getNextSpeedChangeTimeUs(timeUs: Long): Long = C.TIME_UNSET
    }

    private fun buildPlan(project: Project, safe: Boolean): Plan {
        TextRenderer.init(app)
        val warnings = ArrayList<String>()
        val clips = project.clips.filter { it.durationMs > 0 || it.type == "image" }
        require(clips.isNotEmpty()) { "אין קליפים בפרויקט" }
        val p = project.copy(clips = clips, quality = if (safe) min(project.quality, 1080) else project.quality)
        var (w, h) = p.outputSize()
        w = max(2, (w / 2) * 2); h = max(2, (h / 2) * 2)
        val fps = when { p.fps >= 50 -> 60; p.fps <= 25 -> 24; else -> 30 }
        val durations = clips.map { clipOutDurMs(it) }
        val totalMs = durations.sum()
        val totalUs = totalMs * 1000

        // ---------------- main sequence
        val bgMode = if (p.background == "blur") ClipRenderSpec.BG_BLUR else ClipRenderSpec.BG_COLOR
        val bgColor = when (p.background) {
            "white" -> Color.WHITE
            "color" -> p.backgroundColor or (0xFF shl 24)
            else -> Color.BLACK
        }
        val specs = ArrayList<ClipRenderSpec>()
        clips.forEachIndexed { i, clip ->
            val dUs = durations[i] * 1000
            var s = ClipRenderSpec(
                outW = w, outH = h, rotation = clip.rotation, flipH = clip.flipH, flipV = clip.flipV,
                cropL = clip.cropL.coerceIn(0f, 0.45f), cropT = clip.cropT.coerceIn(0f, 0.45f),
                cropR = clip.cropR.coerceIn(0f, 0.45f), cropB = clip.cropB.coerceIn(0f, 0.45f),
                fill = p.fill, bgMode = bgMode, bgColor = bgColor, grade = Looks.grade(clip),
                kenBurns = clip.kenBurns, durationUs = dUs,
            )
            if (clip.transitionIn != "none" && ClipRenderSpec.transitionCode(clip.transitionIn) != 0) {
                val prevDur = if (i > 0) durations[i - 1] else Long.MAX_VALUE
                val tMs = min(clip.transitionMs.coerceIn(100, 3000), min(durations[i] / 2, prevDur)).coerceAtLeast(0)
                if (tMs >= 80) {
                    val prevClip = clips.getOrNull(i - 1)
                    s = s.copy(
                        transition = clip.transitionIn, transitionUs = tMs * 1000,
                        prev = if (i > 0) specs[i - 1].copy(transition = "none", prev = null, prevFrame = null) else null,
                        prevFrame = if (prevClip != null) ({ FrameGrabber.lastFrame(app, prevClip, max(w, h)) }) else null,
                    )
                }
            }
            specs += s
        }

        // speech activity of clips (for ducking), on the output timeline
        val needDuck = p.duckMusic && p.audios.any { it.kind == "music" }
        val speechRegions = ArrayList<LongArray>()
        if (needDuck) {
            var off = 0L
            val budgetMs = 20 * 60_000L
            var analysed = 0L
            clips.forEachIndexed { i, clip ->
                if (clip.type != "image" && clip.hasAudio && clip.volume > 0.05f) {
                    val regions = if (analysed + clip.trimmedMs <= budgetMs) speechRanges(clip) else null
                    analysed += clip.trimmedMs
                    if (regions == null) speechRegions += longArrayOf(off * 1000, (off + durations[i]) * 1000)
                    else regions.forEach { (a, b) ->
                        speechRegions += longArrayOf((off + ((a - clip.startMs) / clip.speed).toLong()) * 1000, (off + ((b - clip.startMs) / clip.speed).toLong()) * 1000)
                    }
                }
                off += durations[i]
            }
            p.audios.filter { it.kind == "voiceover" }.forEach { a ->
                val len = audioPlacedLenMs(a, totalMs)
                if (len > 0) speechRegions += longArrayOf(a.startMs * 1000, (a.startMs + len) * 1000)
            }
        }
        val duckRegions = Envelope.merge(speechRegions)
        val masterFadeUs = if (p.fadeInOut) min(600_000L, totalUs / 4) else 0L
        fun master(tOut: Long): Float = if (masterFadeUs > 0) Envelope.fades(tOut, totalUs, masterFadeUs, masterFadeUs) else 1f

        val mainItems = ArrayList<EditedMediaItem>()
        var offUs = 0L
        clips.forEachIndexed { i, clip ->
            val dUs = durations[i] * 1000
            val isImage = clip.type == "image"
            val mi = MediaItem.Builder().setUri(Uri.parse(clip.uri))
            if (isImage) {
                mi.setImageDurationMs(durations[i]).setMimeType(imageMime(clip.uri))
            } else {
                mi.setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionMs(clip.startMs).setEndPositionMs(clip.endMs).build()
                )
            }
            val video = ArrayList<Effect>()
            preScale(clip, w, h)?.let { video += it }
            if (safe) video += builtInChain(clip, specs[i], w, h) else video += ClipRenderEffect(specs[i])
            val audio = ArrayList<AudioProcessor>()
            val itemOff = offUs
            val vol = clip.volume.coerceIn(0f, 4f)
            val fin = clip.audioFadeInMs.coerceAtLeast(0) * 1000
            val fout = clip.audioFadeOutMs.coerceAtLeast(0) * 1000
            if (!isImage && (vol != 1f || fin > 0 || fout > 0 || clip.denoise || masterFadeUs > 0)) {
                audio += GainEnvelopeProcessor({ t -> vol * Envelope.fades(t, dUs, fin, fout) * master(itemOff + t) }, clip.denoise)
            }
            val b = EditedMediaItem.Builder(mi.build())
                .setEffects(Effects(audio, video))
                .setFrameRate(fps)
            if (!isImage && clip.speed != 1f) b.setSpeed(SpeedParameters(ConstantSpeed(clip.speed.coerceIn(0.1f, 16f)), true))
            mainItems += b.build()
            offUs += dUs
        }
        val mainSeq = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO)).addItems(mainItems).build()

        // ---------------- audio sequences
        val audioSeqs = ArrayList<EditedMediaItemSequence>()
        for (a in p.audios) {
            try { audioSequence(a, totalMs, needDuck && a.kind == "music", duckRegions, ::master)?.let { audioSeqs += it } }
            catch (e: Exception) { warnings += "שמע \"${a.name}\" דולג" }
        }

        // ---------------- PiP
        val pips = if (safe) emptyList() else p.overlays.filter { it.kind == "video" && it.uri.isNotEmpty() && it.startMs < totalMs && it.endMs > it.startMs }
        if (safe && p.overlays.any { it.kind == "video" }) warnings += "תמונה-בתוך-תמונה הושמטה במצב בטוח"
        val pipSeqs = ArrayList<EditedMediaItemSequence>()
        val pipWindows = ArrayList<Overlay>()
        // later overlays are drawn on top: sequence index 1 is the top-most
        for (ov in pips.reversed()) {
            pipSequence(ov, w, h, fps, totalUs)?.let { pipSeqs += it; pipWindows += ov }
        }

        // ---------------- composition effects (texts, stickers, images, global fade)
        val elements = ArrayList<TimedElement>()
        for (t in p.texts) {
            if (t.text.isBlank() || t.endMs <= t.startMs || t.startMs >= totalMs) continue
            val style = TextRenderer.styleFor(t, p.captionStyle)
            val anim = if (t.kind == "caption" && t.animation == "none" && p.captionStyle == "karaoke") "none" else t.animation
            elements += TextElement(t.copy(endMs = min(t.endMs, totalMs)), style, w, h, anim)
        }
        for (ov in p.overlays) {
            if ((ov.kind == "image" && ov.uri.isNotEmpty()) || (ov.kind == "sticker" && ov.emoji.isNotEmpty())) {
                if (ov.endMs > ov.startMs && ov.startMs < totalMs) elements += PictureElement(app, ov.copy(endMs = min(ov.endMs, totalMs)), w)
            }
        }
        val globalVideo = ArrayList<Effect>()
        // texts above pictures: pictures first
        val pictureLanes = LaneOverlay.pack(elements.filterIsInstance<PictureElement>())
        val textLanes = LaneOverlay.pack(elements.filterIsInstance<TextElement>())
        globalVideo += LaneOverlay.effects(pictureLanes.map { it as TextureOverlay } + textLanes)
        if (masterFadeUs > 0) globalVideo += fadeEffect(totalUs, masterFadeUs)

        // ---------------- assemble
        val sequences = ArrayList<EditedMediaItemSequence>()
        var compositorSettings: VideoCompositorSettings? = null
        if (pipSeqs.isNotEmpty()) {
            sequences += clockSequence(totalMs, fps)
            sequences += pipSeqs
            sequences += mainSeq
            val windows = pipWindows.toList()
            compositorSettings = PipCompositorSettings(w, h, windows)
        } else {
            sequences += mainSeq
        }
        sequences += audioSeqs
        val builder = Composition.Builder(sequences)
            .setEffects(Effects(emptyList(), globalVideo))
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
        compositorSettings?.let { builder.setVideoCompositorSettings(it) }
        lastWarnings = warnings
        return Plan(builder.build(), w to h, fps, canFallback = !safe)
    }

    // ---------------------------------------------------------------- helpers

    /** Safe-mode video chain made only of stock Media3 effects (no custom shader, no transitions/Ken Burns). */
    private fun builtInChain(clip: Clip, s: ClipRenderSpec, w: Int, h: Int): List<Effect> {
        val list = ArrayList<Effect>()
        val rot = ((clip.rotation % 360) + 360) % 360
        if (rot != 0) list += ScaleAndRotateTransformation.Builder().setRotationDegrees((360 - rot).toFloat()).build()
        if (clip.flipH || clip.flipV) list += ScaleAndRotateTransformation.Builder()
            .setScale(if (clip.flipH) -1f else 1f, if (clip.flipV) -1f else 1f).build()
        if (s.cropL > 0f || s.cropR > 0f || s.cropT > 0f || s.cropB > 0f) {
            list += Crop(-1f + 2f * s.cropL, 1f - 2f * s.cropR, -1f + 2f * s.cropB, 1f - 2f * s.cropT)
        }
        val a = s.grade.filter.then(s.grade.user)
        if (!a.isIdentity) {
            val m = FloatArray(16)
            // column-major 4x4 with the offset in the 4th column
            for (r in 0..2) { for (c in 0..2) m[c * 4 + r] = a.m[r * 3 + c]; m[12 + r] = a.o[r] }
            m[15] = 1f
            list += RgbMatrix { _, _ -> m }
        }
        list += Presentation.createForWidthAndHeight(w, h, if (s.fill) Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP else Presentation.LAYOUT_SCALE_TO_FIT)
        return list
    }

    private fun clipOutDurMs(c: Clip): Long =
        if (c.type == "image") max(100L, if (c.durationMs > 0) c.durationMs else c.trimmedMs.coerceAtLeast(3000)) else max(1L, c.durationMs)

    private fun imageMime(uri: String): String {
        val t = try { app.contentResolver.getType(Uri.parse(uri)) } catch (_: Exception) { null }
        if (t != null && t.startsWith("image/")) return t
        val l = uri.lowercase()
        return when {
            l.endsWith(".png") -> MimeTypes.IMAGE_PNG
            l.endsWith(".webp") -> MimeTypes.IMAGE_WEBP
            l.endsWith(".heic") || l.endsWith(".heif") -> MimeTypes.IMAGE_HEIF
            else -> MimeTypes.IMAGE_JPEG
        }
    }

    /** Mip-mapped pre-downscale for sources much larger than needed (avoids aliasing, saves GPU). */
    private fun preScale(clip: Clip, w: Int, h: Int): Presentation? {
        if (clip.type == "image") return null // the bitmap loader already caps the size
        val srcLong = max(clip.width, clip.height)
        val srcShort = min(clip.width, clip.height)
        if (srcLong <= 0 || srcShort <= 0) return null
        val zoom = if (clip.kenBurns != "none") 1.25f else 1f
        val crop = 1f - max(clip.cropL + clip.cropR, clip.cropT + clip.cropB).coerceIn(0f, 0.9f)
        val need = max(w, h) * 1.3f * zoom / crop
        if (need >= srcLong * 0.6f) return null
        val f = need / srcLong
        val tw = (clip.width * f).roundToInt().coerceAtLeast(2) / 2 * 2
        val th = (clip.height * f).roundToInt().coerceAtLeast(2) / 2 * 2
        return Presentation.createForWidthAndHeight(tw, th, Presentation.LAYOUT_SCALE_TO_FIT)
            .copyWithTextureMinFilter(C.TEXTURE_MIN_FILTER_LINEAR_MIPMAP_LINEAR)
    }

    /** Speech/sound ranges (source ms) of a clip, from RMS levels with hysteresis. Null if unavailable. */
    private fun speechRanges(clip: Clip): List<Pair<Long, Long>>? {
        val win = 100L
        val lv = Analyzer.audioLevels(app, Uri.parse(clip.uri), clip.startMs, clip.endMs, win) ?: return emptyList()
        if (lv.isEmpty()) return emptyList()
        val sorted = lv.sorted()
        val floor = sorted[(sorted.size * 0.2).toInt().coerceIn(0, sorted.size - 1)]
        val thr = max(0.02f, floor * 2.5f)
        val out = ArrayList<Pair<Long, Long>>()
        var i = 0
        while (i < lv.size) {
            if (lv[i] < thr) { i++; continue }
            var j = i
            var quiet = 0
            while (j < lv.size && quiet < 4) { if (lv[j] < thr) quiet++ else quiet = 0; j++ }
            out += (clip.startMs + i * win) to min(clip.endMs, clip.startMs + (j - quiet) * win + win)
            i = j
        }
        return out
    }

    private fun audioDurationMs(uri: String): Long = try {
        val r = MediaMetadataRetriever()
        r.setDataSource(app, Uri.parse(uri))
        val d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        r.release(); d
    } catch (_: Exception) { 0L }

    private fun audioSegment(a: AudioItem): Pair<Long, Long> {
        val start = a.sourceStartMs.coerceAtLeast(0)
        var end = a.sourceEndMs
        if (end <= start) {
            val d = if (a.sourceDurationMs > 0) a.sourceDurationMs else audioDurationMs(a.uri)
            end = d
        }
        return start to end
    }

    private fun audioPlacedLenMs(a: AudioItem, totalMs: Long): Long {
        val (s, e) = audioSegment(a)
        val seg = e - s
        val avail = totalMs - a.startMs
        if (seg <= 0 || avail <= 0) return 0
        return if (a.loop) avail else min(seg, avail)
    }

    private fun audioSequence(
        a: AudioItem, totalMs: Long, duck: Boolean, duckRegions: List<LongArray>, master: (Long) -> Float,
    ): EditedMediaItemSequence? {
        val (s, e) = audioSegment(a)
        val seg = e - s
        val startMs = a.startMs.coerceAtLeast(0)
        val avail = totalMs - startMs
        if (seg < 50 || avail < 50 || !PcmDecoder.hasAudio(app, Uri.parse(a.uri))) return null
        val placed = if (a.loop) avail else min(seg, avail)
        val placedUs = placed * 1000
        val fin = a.fadeInMs.coerceAtLeast(0) * 1000
        val fout = a.fadeOutMs.coerceAtLeast(0) * 1000
        val vol = a.volume.coerceIn(0f, 4f)
        val level = 0.3f
        val b = EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_AUDIO))
        if (startMs > 0) b.addGap(startMs * 1000)
        var remaining = placed
        var copyOff = 0L
        var count = 0
        while (remaining >= 50 && count < 500) {
            val len = min(seg, remaining)
            val off = copyOff
            val mi = MediaItem.Builder().setUri(Uri.parse(a.uri))
                .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(s).setEndPositionMs(s + len).build())
                .build()
            val gain = GainEnvelopeProcessor({ t ->
                val T = off * 1000 + t
                val outT = startMs * 1000 + T
                vol * Envelope.fades(T, placedUs, fin, fout) * master(outT) *
                    (if (duck) Envelope.duck(outT, duckRegions, level) else 1f)
            })
            b.addItem(EditedMediaItem.Builder(mi).setRemoveVideo(true).setEffects(Effects(listOf<AudioProcessor>(gain), emptyList())).build())
            remaining -= len; copyOff += len; count++
            if (!a.loop) break
        }
        return b.build()
    }

    private fun pipSequence(ov: Overlay, w: Int, h: Int, fps: Int, totalUs: Long): EditedMediaItemSequence? {
        val startUs = ov.startMs * 1000
        val endUs = min(ov.endMs * 1000, totalUs)
        if (endUs - startUs < 100_000) return null
        val probe = Analyzer.probe(app, Uri.parse(ov.uri)) ?: return null
        val srcStart = ov.sourceStartMs.coerceAtLeast(0)
        val len = min((endUs - startUs) / 1000, probe.durationMs - srcStart)
        if (len < 100) return null
        val aspect = if (probe.width > 0 && probe.height > 0) probe.width.toFloat() / probe.height else 16f / 9f
        val pw = ((ov.scale.coerceIn(0.05f, 1f) * w).roundToInt() / 2 * 2).coerceAtLeast(16)
        val ph = ((pw / aspect).roundToInt() / 2 * 2).coerceAtLeast(16)
        val withAudio = ov.volume > 0.01f && probe.hasAudio
        val types = if (withAudio) setOf(C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_VIDEO) else setOf(C.TRACK_TYPE_VIDEO)
        val mi = MediaItem.Builder().setUri(Uri.parse(ov.uri))
            .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(srcStart).setEndPositionMs(srcStart + len).build())
            .build()
        val spec = ClipRenderSpec(outW = pw, outH = ph, fill = true, grade = Grade(Affine.IDENTITY, FloatArray(3), FloatArray(3), Affine.IDENTITY, 0f, 0f))
        val audio = if (withAudio) listOf<AudioProcessor>(GainEnvelopeProcessor({ ov.volume.coerceIn(0f, 4f) })) else emptyList()
        val item = EditedMediaItem.Builder(mi)
            .setEffects(Effects(audio, listOf<Effect>(ClipRenderEffect(spec))))
            .setRemoveAudio(!withAudio)
            .setFrameRate(fps)
            .build()
        val b = EditedMediaItemSequence.Builder(types)
        if (startUs > 0) b.addGap(startUs)
        b.addItem(item)
        val tail = totalUs - (startUs + len * 1000)
        if (tail > 1000) b.addGap(tail)
        return b.build()
    }

    /** Transparent image sequence at exactly [fps] that drives output timing when PiP layers are present. */
    private fun clockSequence(totalMs: Long, fps: Int): EditedMediaItemSequence {
        val f = File(app.cacheDir, "clock_frame.png")
        if (!f.exists()) {
            val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
        }
        val mi = MediaItem.Builder().setUri(Uri.fromFile(f)).setMimeType(MimeTypes.IMAGE_PNG).setImageDurationMs(totalMs).build()
        val item = EditedMediaItem.Builder(mi).setFrameRate(fps).build()
        return EditedMediaItemSequence.Builder(setOf(C.TRACK_TYPE_VIDEO)).addItem(item).build()
    }

    private class PipCompositorSettings(private val w: Int, private val h: Int, private val pips: List<Overlay>) : VideoCompositorSettings {
        private val hidden: OverlaySettings = StaticOverlaySettings.Builder().setAlphaScale(0f).build()
        private val full: OverlaySettings = StaticOverlaySettings.Builder().build()
        private val shown = pips.map { ov ->
            StaticOverlaySettings.Builder()
                .setBackgroundFrameAnchor(ov.x.coerceIn(-1.5f, 1.5f), ov.y.coerceIn(-1.5f, 1.5f))
                .setRotationDegrees(-ov.rotation)
                .setAlphaScale(ov.opacity.coerceIn(0f, 1f))
                .build()
        }

        override fun getOutputSize(inputSizes: List<Size>): Size = Size(w, h)

        override fun getOverlaySettings(inputId: Int, presentationTimeUs: Long): OverlaySettings {
            if (inputId == 0) return hidden
            val k = inputId - 1
            if (k in pips.indices) {
                val ov = pips[k]
                return if (presentationTimeUs >= ov.startMs * 1000 && presentationTimeUs < ov.endMs * 1000) shown[k] else hidden
            }
            return full
        }
    }

    private fun fadeEffect(totalUs: Long, fadeUs: Long): Effect = RgbMatrix { t, _ ->
        val k = minOf(1f, t.toFloat() / fadeUs, (totalUs - t).toFloat() / fadeUs).coerceIn(0f, 1f)
        val m = FloatArray(16)
        m[0] = k; m[5] = k; m[10] = k; m[15] = 1f
        m
    }
}

/** Grabs still frames for transitions (previous clip's last frame), in display orientation. */
internal object FrameGrabber {
    fun lastFrame(context: Context, clip: Clip, maxSide: Int): Bitmap? {
        val side = maxSide.coerceIn(320, 1920)
        if (clip.type == "image") return PictureElement.decodeScaled(context, Uri.parse(clip.uri), side)?.let { b ->
            if (b.width > side || b.height > side) {
                val f = side.toFloat() / max(b.width, b.height)
                Bitmap.createScaledBitmap(b, (b.width * f).toInt().coerceAtLeast(2), (b.height * f).toInt().coerceAtLeast(2), true).also { if (it !== b) b.recycle() }
            } else b
        }
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, Uri.parse(clip.uri))
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val vw = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 16
            val vh = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 9
            val f = min(1f, side.toFloat() / max(vw, vh))
            val tUs = max(clip.startMs, clip.endMs - 50) * 1000
            var bmp = r.getScaledFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST, (vw * f).toInt().coerceAtLeast(2), (vh * f).toInt().coerceAtLeast(2))
                ?: r.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return null
            // Some devices return unrotated frames: fix orientation to match the display size.
            val dispLandscape = if (rot == 90 || rot == 270) vh > vw else vw > vh
            val bmpLandscape = bmp.width > bmp.height
            if (rot % 180 != 0 && vw != vh && dispLandscape != bmpLandscape) {
                val m = Matrix().apply { postRotate(rot.toFloat()) }
                val rb = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                if (rb !== bmp) bmp.recycle()
                bmp = rb
            }
            bmp
        } catch (_: Throwable) {
            null
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }
}
