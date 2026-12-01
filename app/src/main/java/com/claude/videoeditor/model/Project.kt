package com.claude.videoeditor.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/*
 * SHARED DATA MODEL — contract between the engine (export/analysis) and the UI.
 * Rules: do not rename or remove fields. New fields must have defaults and be added to toJson/fromJson.
 */

fun newId(): String = UUID.randomUUID().toString().take(8)

private fun JSONObject.f(k: String, d: Float) = optDouble(k, d.toDouble()).toFloat()

data class Clip(
    val id: String = newId(),
    val uri: String,
    val name: String,
    val sourceDurationMs: Long,
    val startMs: Long = 0,
    val endMs: Long = sourceDurationMs,
    val speed: Float = 1f,
    val volume: Float = 1f,
    val filter: String = "none",
    val filterStrength: Float = 1f,   // 0..1
    val brightness: Float = 0f,       // -1..1
    val contrast: Float = 0f,         // -1..1
    val saturation: Float = 0f,       // -100..100
    val warmth: Float = 0f,           // -1..1
    val vignette: Float = 0f,         // 0..1
    val width: Int = 1920,
    val height: Int = 1080,
    val hasAudio: Boolean = true,
    val type: String = "video",       // video | image
    val rotation: Int = 0,            // 0, 90, 180, 270 (extra rotation applied by user)
    val flipH: Boolean = false,
    val flipV: Boolean = false,
    val cropL: Float = 0f, val cropT: Float = 0f, val cropR: Float = 0f, val cropB: Float = 0f, // fractions 0..0.5
    val kenBurns: String = "none",    // none | zoom_in | zoom_out | pan_left | pan_right
    val transitionIn: String = "none",// none | fade | dissolve | slide_left | slide_right | slide_up | zoom | wipe | blur | flash
    val transitionMs: Long = 500,
    val audioFadeInMs: Long = 0,
    val audioFadeOutMs: Long = 0,
    val reversed: Boolean = false,
    val denoise: Boolean = false,
) {
    val trimmedMs: Long get() = (endMs - startMs).coerceAtLeast(0)
    val durationMs: Long get() = (trimmedMs / speed).toLong()

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("uri", uri).put("name", name)
        .put("sourceDurationMs", sourceDurationMs).put("startMs", startMs).put("endMs", endMs)
        .put("speed", speed.toDouble()).put("volume", volume.toDouble()).put("filter", filter)
        .put("filterStrength", filterStrength.toDouble())
        .put("brightness", brightness.toDouble()).put("contrast", contrast.toDouble())
        .put("saturation", saturation.toDouble()).put("warmth", warmth.toDouble()).put("vignette", vignette.toDouble())
        .put("width", width).put("height", height).put("hasAudio", hasAudio)
        .put("type", type).put("rotation", rotation).put("flipH", flipH).put("flipV", flipV)
        .put("cropL", cropL.toDouble()).put("cropT", cropT.toDouble()).put("cropR", cropR.toDouble()).put("cropB", cropB.toDouble())
        .put("kenBurns", kenBurns).put("transitionIn", transitionIn).put("transitionMs", transitionMs)
        .put("audioFadeInMs", audioFadeInMs).put("audioFadeOutMs", audioFadeOutMs)
        .put("reversed", reversed).put("denoise", denoise)

    companion object {
        fun fromJson(o: JSONObject) = Clip(
            id = o.optString("id", newId()),
            uri = o.getString("uri"),
            name = o.optString("name", "clip"),
            sourceDurationMs = o.getLong("sourceDurationMs"),
            startMs = o.optLong("startMs", 0),
            endMs = o.optLong("endMs", o.getLong("sourceDurationMs")),
            speed = o.f("speed", 1f), volume = o.f("volume", 1f),
            filter = o.optString("filter", "none"), filterStrength = o.f("filterStrength", 1f),
            brightness = o.f("brightness", 0f), contrast = o.f("contrast", 0f), saturation = o.f("saturation", 0f),
            warmth = o.f("warmth", 0f), vignette = o.f("vignette", 0f),
            width = o.optInt("width", 1920), height = o.optInt("height", 1080), hasAudio = o.optBoolean("hasAudio", true),
            type = o.optString("type", "video"), rotation = o.optInt("rotation", 0),
            flipH = o.optBoolean("flipH", false), flipV = o.optBoolean("flipV", false),
            cropL = o.f("cropL", 0f), cropT = o.f("cropT", 0f), cropR = o.f("cropR", 0f), cropB = o.f("cropB", 0f),
            kenBurns = o.optString("kenBurns", "none"), transitionIn = o.optString("transitionIn", "none"),
            transitionMs = o.optLong("transitionMs", 500),
            audioFadeInMs = o.optLong("audioFadeInMs", 0), audioFadeOutMs = o.optLong("audioFadeOutMs", 0),
            reversed = o.optBoolean("reversed", false), denoise = o.optBoolean("denoise", false),
        )
    }
}

/**
 * Text on screen, timed on the OUTPUT timeline. x,y in -1..1 (y up). size = fraction of frame height.
 * kind = "text" (title/free text) or "caption" (auto subtitles).
 */
data class TextItem(
    val id: String = newId(),
    val text: String,
    val startMs: Long,
    val endMs: Long,
    val x: Float = 0f,
    val y: Float = -0.7f,
    val size: Float = 0.07f,
    val color: Int = 0xFFFFFFFF.toInt(),
    val background: Boolean = true,
    val kind: String = "text",
    val font: String = "default",      // default | serif | mono | condensed | rounded | handwriting
    val bold: Boolean = true,
    val outline: Boolean = false,
    val shadow: Boolean = true,
    val bgColor: Int = 0x96000000.toInt(),
    val animation: String = "none",    // none | fade | pop | slide_up | typewriter | bounce
    val rotation: Float = 0f,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("text", text).put("startMs", startMs).put("endMs", endMs)
        .put("x", x.toDouble()).put("y", y.toDouble()).put("size", size.toDouble())
        .put("color", color).put("background", background).put("kind", kind).put("font", font)
        .put("bold", bold).put("outline", outline).put("shadow", shadow).put("bgColor", bgColor)
        .put("animation", animation).put("rotation", rotation.toDouble())

    companion object {
        fun fromJson(o: JSONObject) = TextItem(
            id = o.optString("id", newId()), text = o.getString("text"),
            startMs = o.getLong("startMs"), endMs = o.getLong("endMs"),
            x = o.f("x", 0f), y = o.f("y", -0.7f), size = o.f("size", 0.07f),
            color = o.optInt("color", 0xFFFFFFFF.toInt()), background = o.optBoolean("background", true),
            kind = o.optString("kind", "text"), font = o.optString("font", "default"),
            bold = o.optBoolean("bold", true), outline = o.optBoolean("outline", false), shadow = o.optBoolean("shadow", true),
            bgColor = o.optInt("bgColor", 0x96000000.toInt()), animation = o.optString("animation", "none"),
            rotation = o.f("rotation", 0f),
        )
    }
}

/**
 * Visual overlay on the OUTPUT timeline: picture-in-picture video, image, or emoji/sticker.
 * x,y center in -1..1 (y up); scale = overlay width as fraction of frame width.
 */
data class Overlay(
    val id: String = newId(),
    val kind: String,                  // video | image | sticker
    val uri: String = "",              // for video/image
    val emoji: String = "",            // for sticker
    val name: String = "",
    val startMs: Long,
    val endMs: Long,
    val sourceStartMs: Long = 0,       // for video
    val x: Float = 0.5f,
    val y: Float = 0.5f,
    val scale: Float = 0.35f,
    val rotation: Float = 0f,
    val opacity: Float = 1f,
    val volume: Float = 0f,
    val width: Int = 0,
    val height: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("kind", kind).put("uri", uri).put("emoji", emoji).put("name", name)
        .put("startMs", startMs).put("endMs", endMs).put("sourceStartMs", sourceStartMs)
        .put("x", x.toDouble()).put("y", y.toDouble()).put("scale", scale.toDouble())
        .put("rotation", rotation.toDouble()).put("opacity", opacity.toDouble()).put("volume", volume.toDouble())
        .put("width", width).put("height", height)

    companion object {
        fun fromJson(o: JSONObject) = Overlay(
            id = o.optString("id", newId()), kind = o.getString("kind"), uri = o.optString("uri", ""),
            emoji = o.optString("emoji", ""), name = o.optString("name", ""),
            startMs = o.getLong("startMs"), endMs = o.getLong("endMs"), sourceStartMs = o.optLong("sourceStartMs", 0),
            x = o.f("x", 0.5f), y = o.f("y", 0.5f), scale = o.f("scale", 0.35f), rotation = o.f("rotation", 0f),
            opacity = o.f("opacity", 1f), volume = o.f("volume", 0f),
            width = o.optInt("width", 0), height = o.optInt("height", 0),
        )
    }
}

/** Audio on the OUTPUT timeline: music, voiceover or sound effect. */
data class AudioItem(
    val id: String = newId(),
    val kind: String = "music",        // music | voiceover | sfx
    val uri: String,
    val name: String,
    val startMs: Long = 0,             // position on output timeline
    val sourceStartMs: Long = 0,
    val sourceEndMs: Long = 0,         // 0 = until end of file
    val sourceDurationMs: Long = 0,
    val volume: Float = 0.8f,
    val fadeInMs: Long = 0,
    val fadeOutMs: Long = 0,
    val loop: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("kind", kind).put("uri", uri).put("name", name).put("startMs", startMs)
        .put("sourceStartMs", sourceStartMs).put("sourceEndMs", sourceEndMs).put("sourceDurationMs", sourceDurationMs)
        .put("volume", volume.toDouble()).put("fadeInMs", fadeInMs).put("fadeOutMs", fadeOutMs).put("loop", loop)

    companion object {
        fun fromJson(o: JSONObject) = AudioItem(
            id = o.optString("id", newId()), kind = o.optString("kind", "music"), uri = o.getString("uri"),
            name = o.optString("name", "audio"), startMs = o.optLong("startMs", 0),
            sourceStartMs = o.optLong("sourceStartMs", 0), sourceEndMs = o.optLong("sourceEndMs", 0),
            sourceDurationMs = o.optLong("sourceDurationMs", 0), volume = o.f("volume", 0.8f),
            fadeInMs = o.optLong("fadeInMs", 0), fadeOutMs = o.optLong("fadeOutMs", 0), loop = o.optBoolean("loop", false),
        )
    }
}

/** A caption segment from speech recognition, in SOURCE time of one clip. */
data class Caption(val startMs: Long, val endMs: Long, val text: String)

data class Project(
    val id: String = newId(),
    val name: String = "פרויקט חדש",
    val clips: List<Clip> = emptyList(),
    val texts: List<TextItem> = emptyList(),
    val overlays: List<Overlay> = emptyList(),
    val audios: List<AudioItem> = emptyList(),
    val aspect: String = "original",   // original, 9:16, 16:9, 1:1, 4:5, 21:9
    val fill: Boolean = true,          // crop to fill vs fit
    val background: String = "black",  // black | blur | white | color  (used when fill=false)
    val backgroundColor: Int = 0xFF000000.toInt(),
    val quality: Int = 1080,           // short side in px: 480, 720, 1080, 1440, 2160
    val fps: Int = 30,                 // 24, 30, 60
    val bitrateMbps: Int = 0,          // 0 = auto
    val fadeInOut: Boolean = false,
    val duckMusic: Boolean = true,     // lower music under speech/voiceover
    val captionStyle: String = "classic", // classic | bold_yellow | boxed | karaoke | minimal
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val totalMs: Long get() = clips.sumOf { it.durationMs }

    /** Output-timeline start of clip at [index]. */
    fun offsetOf(index: Int): Long = clips.take(index).sumOf { it.durationMs }

    /** Maps a source time inside clip [index] to the output timeline (null if outside the trimmed range). */
    fun sourceToOutput(index: Int, sourceMs: Long): Long? {
        val c = clips.getOrNull(index) ?: return null
        if (sourceMs < c.startMs || sourceMs > c.endMs) return null
        return offsetOf(index) + ((sourceMs - c.startMs) / c.speed).toLong()
    }

    /** Maps output time to (clipIndex, sourceMs). */
    fun outputToSource(outputMs: Long): Pair<Int, Long>? {
        var acc = 0L
        for ((i, c) in clips.withIndex()) {
            if (outputMs < acc + c.durationMs || i == clips.lastIndex) {
                return i to (c.startMs + ((outputMs - acc).coerceAtLeast(0) * c.speed).toLong()).coerceAtMost(c.endMs)
            }
            acc += c.durationMs
        }
        return null
    }

    /** Backwards-compat helper: first music track. */
    val music: AudioItem? get() = audios.firstOrNull { it.kind == "music" }

    /** Replaces the first music track (null = remove all music). */
    fun withMusic(m: AudioItem?): Project = copy(audios = audios.filterNot { it.kind == "music" } + listOfNotNull(m))

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name)
        .put("clips", JSONArray().apply { clips.forEach { put(it.toJson()) } })
        .put("texts", JSONArray().apply { texts.forEach { put(it.toJson()) } })
        .put("overlays", JSONArray().apply { overlays.forEach { put(it.toJson()) } })
        .put("audios", JSONArray().apply { audios.forEach { put(it.toJson()) } })
        .put("aspect", aspect).put("fill", fill).put("background", background).put("backgroundColor", backgroundColor)
        .put("quality", quality).put("fps", fps).put("bitrateMbps", bitrateMbps)
        .put("fadeInOut", fadeInOut).put("duckMusic", duckMusic).put("captionStyle", captionStyle)
        .put("updatedAt", updatedAt)

    companion object {
        fun fromJson(o: JSONObject): Project {
            fun arr(k: String) = o.optJSONArray(k) ?: JSONArray()
            val c = arr("clips"); val t = arr("texts"); val ov = arr("overlays"); val au = arr("audios")
            val audios = (0 until au.length()).map { AudioItem.fromJson(au.getJSONObject(it)) }.toMutableList()
            // migrate v1 "music" field
            o.optJSONObject("music")?.let { m ->
                if (audios.none { it.kind == "music" }) audios += AudioItem(kind = "music", uri = m.getString("uri"),
                    name = m.optString("name", "music"), volume = m.f("volume", 0.5f), loop = true)
            }
            return Project(
                id = o.optString("id", newId()), name = o.optString("name", "פרויקט חדש"),
                clips = (0 until c.length()).map { Clip.fromJson(c.getJSONObject(it)) },
                texts = (0 until t.length()).map { TextItem.fromJson(t.getJSONObject(it)) },
                overlays = (0 until ov.length()).map { Overlay.fromJson(ov.getJSONObject(it)) },
                audios = audios,
                aspect = o.optString("aspect", "original"), fill = o.optBoolean("fill", true),
                background = o.optString("background", "black"), backgroundColor = o.optInt("backgroundColor", 0xFF000000.toInt()),
                quality = o.optInt("quality", 1080), fps = o.optInt("fps", 30), bitrateMbps = o.optInt("bitrateMbps", 0),
                fadeInOut = o.optBoolean("fadeInOut", false), duckMusic = o.optBoolean("duckMusic", true),
                captionStyle = o.optString("captionStyle", "classic"), updatedAt = o.optLong("updatedAt", System.currentTimeMillis()),
            )
        }
    }

    /** Output frame size (even numbers). */
    fun outputSize(): Pair<Int, Int> {
        val q = quality
        fun even(v: Int) = (v / 2) * 2
        return when (aspect) {
            "9:16" -> even(q) to even(q * 16 / 9)
            "16:9" -> even(q * 16 / 9) to even(q)
            "21:9" -> even(q * 21 / 9) to even(q)
            "1:1" -> even(q) to even(q)
            "4:5" -> even(q) to even(q * 5 / 4)
            else -> {
                val first = clips.firstOrNull()
                var w = first?.width ?: 0; var h = first?.height ?: 0
                if (first != null && (first.rotation == 90 || first.rotation == 270)) { val tmp = w; w = h; h = tmp }
                if (first == null || w <= 0 || h <= 0) even(q * 16 / 9) to even(q)
                else if (w >= h) even(q * w / h) to even(q)
                else even(q) to even(q * h / w)
            }
        }
    }
}

val FILTERS = linkedMapOf(
    "none" to "מקורי",
    "vivid" to "חי",
    "cinematic" to "קולנועי",
    "teal_orange" to "טיל-כתום",
    "warm" to "חם",
    "cool" to "קר",
    "golden" to "שעת זהב",
    "film" to "פילם",
    "vintage" to "וינטג'",
    "fade" to "דהוי",
    "sepia" to "ספיה",
    "bw" to "שחור-לבן",
    "noir" to "נואר",
    "dramatic" to "דרמטי",
    "pastel" to "פסטל",
    "cyberpunk" to "סייברפאנק",
    "invert" to "היפוך",
)

val TRANSITIONS = linkedMapOf(
    "none" to "ללא",
    "fade" to "עמעום",
    "dissolve" to "מיזוג",
    "slide_left" to "החלקה ←",
    "slide_right" to "החלקה →",
    "slide_up" to "החלקה ↑",
    "zoom" to "זום",
    "wipe" to "ניגוב",
    "blur" to "טשטוש",
    "flash" to "הבזק",
)

fun formatMs(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val tenth = ((ms % 1000) / 100).coerceAtLeast(0)
    return "%d:%02d.%d".format(s / 60, s % 60, tenth)
}
