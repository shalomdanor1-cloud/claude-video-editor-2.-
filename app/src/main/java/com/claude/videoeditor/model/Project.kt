package com.claude.videoeditor.model

import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

fun newId(): String = UUID.randomUUID().toString().take(8)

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
    val brightness: Float = 0f,   // -1..1
    val contrast: Float = 0f,     // -1..1
    val saturation: Float = 0f,   // -100..100
    val width: Int = 1920,
    val height: Int = 1080,
    val hasAudio: Boolean = true,
) {
    val trimmedMs: Long get() = (endMs - startMs).coerceAtLeast(0)
    val durationMs: Long get() = (trimmedMs / speed).toLong()

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("uri", uri).put("name", name)
        .put("sourceDurationMs", sourceDurationMs).put("startMs", startMs).put("endMs", endMs)
        .put("speed", speed.toDouble()).put("volume", volume.toDouble()).put("filter", filter)
        .put("brightness", brightness.toDouble()).put("contrast", contrast.toDouble())
        .put("saturation", saturation.toDouble())
        .put("width", width).put("height", height).put("hasAudio", hasAudio)

    companion object {
        fun fromJson(o: JSONObject) = Clip(
            id = o.optString("id", newId()),
            uri = o.getString("uri"),
            name = o.optString("name", "clip"),
            sourceDurationMs = o.getLong("sourceDurationMs"),
            startMs = o.optLong("startMs", 0),
            endMs = o.optLong("endMs", o.getLong("sourceDurationMs")),
            speed = o.optDouble("speed", 1.0).toFloat(),
            volume = o.optDouble("volume", 1.0).toFloat(),
            filter = o.optString("filter", "none"),
            brightness = o.optDouble("brightness", 0.0).toFloat(),
            contrast = o.optDouble("contrast", 0.0).toFloat(),
            saturation = o.optDouble("saturation", 0.0).toFloat(),
            width = o.optInt("width", 1920),
            height = o.optInt("height", 1080),
            hasAudio = o.optBoolean("hasAudio", true),
        )
    }
}

/** Text overlay, timed on the output timeline. x,y in -1..1 (y up). size = fraction of frame height. */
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
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("text", text).put("startMs", startMs).put("endMs", endMs)
        .put("x", x.toDouble()).put("y", y.toDouble()).put("size", size.toDouble())
        .put("color", color).put("background", background)

    companion object {
        fun fromJson(o: JSONObject) = TextItem(
            id = o.optString("id", newId()),
            text = o.getString("text"),
            startMs = o.getLong("startMs"),
            endMs = o.getLong("endMs"),
            x = o.optDouble("x", 0.0).toFloat(),
            y = o.optDouble("y", -0.7).toFloat(),
            size = o.optDouble("size", 0.07).toFloat(),
            color = o.optInt("color", 0xFFFFFFFF.toInt()),
            background = o.optBoolean("background", true),
        )
    }
}

data class Music(val uri: String, val name: String, val volume: Float = 0.5f) {
    fun toJson(): JSONObject = JSONObject().put("uri", uri).put("name", name).put("volume", volume.toDouble())

    companion object {
        fun fromJson(o: JSONObject) = Music(o.getString("uri"), o.optString("name", "music"), o.optDouble("volume", 0.5).toFloat())
    }
}

data class Project(
    val clips: List<Clip> = emptyList(),
    val texts: List<TextItem> = emptyList(),
    val music: Music? = null,
    val aspect: String = "original",   // original, 9:16, 16:9, 1:1, 4:5
    val fill: Boolean = true,          // crop to fill vs letterbox
    val quality: Int = 1080,           // short side in px
    val fadeInOut: Boolean = false,
) {
    val totalMs: Long get() = clips.sumOf { it.durationMs }

    /** Output-timeline start of clip at [index]. */
    fun offsetOf(index: Int): Long = clips.take(index).sumOf { it.durationMs }

    fun toJson(): JSONObject = JSONObject()
        .put("clips", JSONArray().apply { clips.forEach { put(it.toJson()) } })
        .put("texts", JSONArray().apply { texts.forEach { put(it.toJson()) } })
        .put("music", music?.toJson() ?: JSONObject.NULL)
        .put("aspect", aspect).put("fill", fill).put("quality", quality).put("fadeInOut", fadeInOut)

    companion object {
        fun fromJson(o: JSONObject): Project {
            val c = o.optJSONArray("clips") ?: JSONArray()
            val t = o.optJSONArray("texts") ?: JSONArray()
            return Project(
                clips = (0 until c.length()).map { Clip.fromJson(c.getJSONObject(it)) },
                texts = (0 until t.length()).map { TextItem.fromJson(t.getJSONObject(it)) },
                music = o.optJSONObject("music")?.let { Music.fromJson(it) },
                aspect = o.optString("aspect", "original"),
                fill = o.optBoolean("fill", true),
                quality = o.optInt("quality", 1080),
                fadeInOut = o.optBoolean("fadeInOut", false),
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
            "1:1" -> even(q) to even(q)
            "4:5" -> even(q) to even(q * 5 / 4)
            else -> {
                val first = clips.firstOrNull()
                if (first == null || first.width <= 0 || first.height <= 0) even(q * 16 / 9) to even(q)
                else if (first.width >= first.height) even(q * first.width / first.height) to even(q)
                else even(q) to even(q * first.height / first.width)
            }
        }
    }
}

val FILTERS = linkedMapOf(
    "none" to "מקורי",
    "vivid" to "חי",
    "cinematic" to "קולנועי",
    "warm" to "חם",
    "cool" to "קר",
    "vintage" to "וינטג'",
    "sepia" to "ספיה",
    "bw" to "שחור-לבן",
    "noir" to "נואר",
    "invert" to "היפוך",
)

fun formatMs(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val tenth = ((ms % 1000) / 100).coerceAtLeast(0)
    return "%d:%02d.%d".format(s / 60, s % 60, tenth)
}
