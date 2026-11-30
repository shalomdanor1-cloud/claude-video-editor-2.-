package com.claude.videoeditor.ai

import com.claude.videoeditor.model.FILTERS
import com.claude.videoeditor.model.Project
import com.claude.videoeditor.model.TextItem
import com.claude.videoeditor.model.formatMs
import com.claude.videoeditor.model.newId
import org.json.JSONArray
import org.json.JSONObject

sealed class DeferredAction {
    data class RemoveSilence(val clip: Int) : DeferredAction()
    data class SplitScenes(val clip: Int) : DeferredAction()
    data class Highlights(val targetMs: Long) : DeferredAction()
    data object Export : DeferredAction()
}

object EditTools {
    const val NAME = "apply_edits"

    fun schema(): JSONObject {
        val opProps = JSONObject()
            .put("op", JSONObject().put("type", "string").put("enum", JSONArray(listOf(
                "trim", "split", "delete", "move", "duplicate", "speed", "volume", "filter", "adjust",
                "add_text", "clear_texts", "remove_silence", "split_scenes", "highlights",
                "set_aspect", "music_volume", "remove_music", "fade", "export"
            ))))
            .put("clip", JSONObject().put("type", "integer").put("description", "אינדקס קליפ (0 = ראשון). -1 = כל הקליפים (עבור filter/adjust/speed/volume/remove_silence)"))
            .put("start_sec", JSONObject().put("type", "number"))
            .put("end_sec", JSONObject().put("type", "number"))
            .put("at_sec", JSONObject().put("type", "number").put("description", "split: זמן בקובץ המקור"))
            .put("to", JSONObject().put("type", "integer").put("description", "move: אינדקס יעד"))
            .put("value", JSONObject().put("description", "speed 0.25-4, volume 0-2, music_volume 0-1, set_aspect original|9:16|16:9|1:1|4:5, fade true/false"))
            .put("name", JSONObject().put("type", "string").put("enum", JSONArray(FILTERS.keys.toList())))
            .put("brightness", JSONObject().put("type", "number").put("description", "-1..1"))
            .put("contrast", JSONObject().put("type", "number").put("description", "-1..1"))
            .put("saturation", JSONObject().put("type", "number").put("description", "-100..100"))
            .put("text", JSONObject().put("type", "string"))
            .put("position", JSONObject().put("type", "string").put("enum", JSONArray(listOf("top", "center", "bottom"))))
            .put("size", JSONObject().put("type", "string").put("enum", JSONArray(listOf("small", "medium", "large"))))
            .put("color", JSONObject().put("type", "string").put("description", "hex כמו #FFFFFF"))
            .put("target_sec", JSONObject().put("type", "number").put("description", "highlights: אורך יעד בשניות"))

        return JSONObject()
            .put("name", NAME)
            .put("description", "מבצע פעולות עריכה על הפרויקט, לפי הסדר.")
            .put("input_schema", JSONObject()
                .put("type", "object")
                .put("properties", JSONObject()
                    .put("summary", JSONObject().put("type", "string").put("description", "תיאור קצר בעברית של מה שנעשה"))
                    .put("operations", JSONObject().put("type", "array").put("items",
                        JSONObject().put("type", "object").put("properties", opProps).put("required", JSONArray().put("op"))
                    )))
                .put("required", JSONArray().put("operations")))
    }

    fun describe(p: Project): String {
        val sb = StringBuilder()
        sb.append("אורך כולל: ${formatMs(p.totalMs)} | יחס: ${p.aspect} | מוזיקה: ${p.music?.let { "${it.name} (ווליום ${it.volume})" } ?: "אין"} | פייד: ${p.fadeInOut}\n")
        sb.append("קליפים:\n")
        p.clips.forEachIndexed { i, c ->
            sb.append("[$i] ${c.name}: מקור ${"%.1f".format(c.sourceDurationMs / 1000f)}ש', חיתוך ${"%.1f".format(c.startMs / 1000f)}-${"%.1f".format(c.endMs / 1000f)}ש', " +
                "מהירות ${c.speed}, ווליום ${c.volume}, פילטר ${c.filter}, ${c.width}x${c.height}, ${if (c.hasAudio) "עם" else "בלי"} שמע, " +
                "מתחיל בסרטון הסופי ב-${"%.1f".format(p.offsetOf(i) / 1000f)}ש'\n")
        }
        if (p.texts.isNotEmpty()) {
            sb.append("טקסטים:\n")
            p.texts.forEach { sb.append("- \"${it.text}\" ${"%.1f".format(it.startMs / 1000f)}-${"%.1f".format(it.endMs / 1000f)}ש'\n") }
        }
        return sb.toString()
    }

    private fun parseColor(s: String?): Int {
        if (s.isNullOrBlank()) return 0xFFFFFFFF.toInt()
        return try {
            val hex = s.removePrefix("#")
            val v = hex.toLong(16)
            if (hex.length <= 6) (0xFF000000 or v).toInt() else v.toInt()
        } catch (e: Exception) { 0xFFFFFFFF.toInt() }
    }

    /** Applies synchronous operations; returns new project plus deferred (analysis/export) actions and a log. */
    fun apply(start: Project, ops: JSONArray): Triple<Project, List<DeferredAction>, List<String>> {
        var p = start
        val deferred = mutableListOf<DeferredAction>()
        val log = mutableListOf<String>()
        for (k in 0 until ops.length()) {
            val o = ops.optJSONObject(k) ?: continue
            val op = o.optString("op")
            val ci = o.optInt("clip", 0)
            fun valid(i: Int) = i in p.clips.indices
            fun targets(): List<Int> = if (ci == -1) p.clips.indices.toList() else listOf(ci).filter { valid(it) }
            try {
                when (op) {
                    "trim" -> if (valid(ci)) {
                        val c = p.clips[ci]
                        val s = if (o.has("start_sec")) (o.getDouble("start_sec") * 1000).toLong() else c.startMs
                        val e = if (o.has("end_sec")) (o.getDouble("end_sec") * 1000).toLong() else c.endMs
                        val ns = s.coerceIn(0, c.sourceDurationMs - 100)
                        val ne = e.coerceIn(ns + 100, c.sourceDurationMs)
                        p = p.copy(clips = p.clips.toMutableList().also { it[ci] = c.copy(startMs = ns, endMs = ne) })
                    }
                    "split" -> if (valid(ci)) {
                        val c = p.clips[ci]
                        val at = (o.optDouble("at_sec", (c.startMs + c.endMs) / 2000.0) * 1000).toLong()
                        if (at > c.startMs + 100 && at < c.endMs - 100) {
                            val a = c.copy(endMs = at)
                            val b = c.copy(id = newId(), startMs = at)
                            p = p.copy(clips = p.clips.toMutableList().also { it[ci] = a; it.add(ci + 1, b) })
                        }
                    }
                    "delete" -> if (valid(ci)) p = p.copy(clips = p.clips.toMutableList().also { it.removeAt(ci) })
                    "move" -> if (valid(ci)) {
                        val to = o.optInt("to", ci).coerceIn(0, p.clips.size - 1)
                        p = p.copy(clips = p.clips.toMutableList().also { val c = it.removeAt(ci); it.add(to, c) })
                    }
                    "duplicate" -> if (valid(ci)) p = p.copy(clips = p.clips.toMutableList().also { it.add(ci + 1, it[ci].copy(id = newId())) })
                    "speed" -> {
                        val v = o.optDouble("value", 1.0).toFloat().coerceIn(0.25f, 4f)
                        p = p.copy(clips = p.clips.mapIndexed { i, c -> if (i in targets()) c.copy(speed = v) else c })
                    }
                    "volume" -> {
                        val v = o.optDouble("value", 1.0).toFloat().coerceIn(0f, 2f)
                        p = p.copy(clips = p.clips.mapIndexed { i, c -> if (i in targets()) c.copy(volume = v) else c })
                    }
                    "filter" -> {
                        val n = o.optString("name", "none").takeIf { it in FILTERS } ?: "none"
                        p = p.copy(clips = p.clips.mapIndexed { i, c -> if (i in targets()) c.copy(filter = n) else c })
                    }
                    "adjust" -> {
                        p = p.copy(clips = p.clips.mapIndexed { i, c ->
                            if (i in targets()) c.copy(
                                brightness = o.optDouble("brightness", c.brightness.toDouble()).toFloat().coerceIn(-1f, 1f),
                                contrast = o.optDouble("contrast", c.contrast.toDouble()).toFloat().coerceIn(-1f, 1f),
                                saturation = o.optDouble("saturation", c.saturation.toDouble()).toFloat().coerceIn(-100f, 100f),
                            ) else c
                        })
                    }
                    "add_text" -> {
                        val text = o.optString("text").ifBlank { null } ?: continue
                        val s = (o.optDouble("start_sec", 0.0) * 1000).toLong().coerceAtLeast(0)
                        val e = (o.optDouble("end_sec", s / 1000.0 + 3) * 1000).toLong().coerceAtLeast(s + 300)
                        val y = when (o.optString("position", "bottom")) { "top" -> 0.75f; "center" -> 0f; else -> -0.72f }
                        val size = when (o.optString("size", "medium")) { "small" -> 0.045f; "large" -> 0.1f; else -> 0.065f }
                        p = p.copy(texts = p.texts + TextItem(text = text, startMs = s, endMs = e, y = y, size = size, color = parseColor(o.optString("color"))))
                    }
                    "clear_texts" -> p = p.copy(texts = emptyList())
                    "remove_silence" -> targets().forEach { deferred += DeferredAction.RemoveSilence(it) }
                    "split_scenes" -> if (valid(ci)) deferred += DeferredAction.SplitScenes(ci)
                    "highlights" -> deferred += DeferredAction.Highlights((o.optDouble("target_sec", 30.0) * 1000).toLong())
                    "set_aspect" -> {
                        val v = o.optString("value", "original")
                        if (v in listOf("original", "9:16", "16:9", "1:1", "4:5")) p = p.copy(aspect = v)
                    }
                    "music_volume" -> p.music?.let { m -> p = p.copy(music = m.copy(volume = o.optDouble("value", 0.5).toFloat().coerceIn(0f, 1f))) }
                    "remove_music" -> p = p.copy(music = null)
                    "fade" -> p = p.copy(fadeInOut = o.optBoolean("value", true))
                    "export" -> deferred += DeferredAction.Export
                    else -> log += "פעולה לא מוכרת: $op"
                }
            } catch (e: Exception) {
                log += "שגיאה ב-$op: ${e.message}"
            }
        }
        return Triple(p, deferred, log)
    }
}
