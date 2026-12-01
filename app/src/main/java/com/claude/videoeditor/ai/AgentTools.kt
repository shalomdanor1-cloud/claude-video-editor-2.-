package com.claude.videoeditor.ai

import com.claude.videoeditor.model.FILTERS
import com.claude.videoeditor.model.Project
import com.claude.videoeditor.model.TRANSITIONS
import org.json.JSONArray
import org.json.JSONObject

/** Tool schemas exposed to Claude and the project description sent with every request. */
object AgentTools {

    private fun num(d: String) = JSONObject().put("type", "number").put("description", d)
    private fun int(d: String) = JSONObject().put("type", "integer").put("description", d)
    private fun bool(d: String) = JSONObject().put("type", "boolean").put("description", d)
    private fun str(d: String, enum: Collection<String>? = null) = JSONObject().put("type", "string").put("description", d)
        .apply { if (enum != null) put("enum", JSONArray(enum.toList())) }
    private fun arr(items: JSONObject, d: String) = JSONObject().put("type", "array").put("items", items).put("description", d)

    private fun tool(name: String, desc: String, props: Map<String, JSONObject> = emptyMap(), required: List<String> = emptyList()) =
        JSONObject().put("name", name).put("description", desc).put("input_schema", JSONObject()
            .put("type", "object")
            .put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } })
            .apply { if (required.isNotEmpty()) put("required", JSONArray(required)) })

    val FONTS = listOf("default", "serif", "mono", "condensed", "rounded", "handwriting")
    val ANIMS = listOf("none", "fade", "pop", "slide_up", "typewriter", "bounce")
    val CAPTION_STYLES = listOf("classic", "bold_yellow", "boxed", "karaoke", "minimal")
    val KEN_BURNS = listOf("none", "zoom_in", "zoom_out", "pan_left", "pan_right")
    val ASPECTS = listOf("original", "9:16", "16:9", "1:1", "4:5", "21:9")

    private val clipsProp = arr(JSONObject().put("type", "integer"), "אינדקסי קליפים. ריק או [-1] = כל הקליפים")

    private val textProps = mapOf(
        "text" to str("התוכן"),
        "start_sec" to num("התחלה בזמן פלט"),
        "end_sec" to num("סוף בזמן פלט"),
        "x" to num("מרכז אופקי -1..1 (0 = מרכז)"),
        "y" to num("מרכז אנכי -1..1 (1 = למעלה, -1 = למטה)"),
        "size" to num("גובה הטקסט כשבר מגובה המסגרת, 0.03..0.2 (ברירת מחדל 0.07)"),
        "color" to str("צבע hex כמו #FFFFFF"),
        "font" to str("גופן", FONTS),
        "bold" to bool("מודגש"),
        "outline" to bool("קו מתאר"),
        "shadow" to bool("צל"),
        "background" to bool("רקע מאחורי הטקסט"),
        "bg_color" to str("צבע רקע hex עם שקיפות, כמו #96000000"),
        "animation" to str("אנימציית כניסה", ANIMS),
        "rotation" to num("סיבוב במעלות"),
    )

    fun tools(): JSONArray = JSONArray().apply {
        put(tool("get_project", "מחזיר את מצב הפרויקט המעודכן המלא (קליפים, טקסטים, תמליל כתוביות, שכבות, שמע, הגדרות)."))
        put(tool("get_frames", "מחזיר תמונות מהסרטון הסופי בזמני פלט נתונים (עד 6), כדי לראות את התוכן.",
            mapOf("times_sec" to arr(JSONObject().put("type", "number"), "זמני פלט בשניות")), listOf("times_sec")))
        put(tool("trim_clip", "קובע את טווח המקור של קליפ (בשניות מקור).",
            mapOf("clip" to int("אינדקס"), "start_sec" to num("התחלה במקור"), "end_sec" to num("סוף במקור")), listOf("clip")))
        put(tool("split", "מפצל קליפ. או לפי זמן פלט (output_sec) או לפי קליפ+זמן מקור.",
            mapOf("output_sec" to num("זמן פלט לפיצול"), "clip" to int("אינדקס קליפ"), "source_sec" to num("זמן מקור בתוך הקליפ"))))
        put(tool("delete_clips", "מוחק קליפים שלמים לפי אינדקס.", mapOf("clips" to clipsProp), listOf("clips")))
        put(tool("delete_range", "מוחק קטע מהסרטון הסופי לפי זמני פלט (מפצל קליפים לפי הצורך) ומזיז טקסטים/כתוביות/שכבות בהתאם. מתאים ל'תחתוך את החלק ש...'.",
            mapOf("start_sec" to num("התחלה (פלט)"), "end_sec" to num("סוף (פלט)")), listOf("start_sec", "end_sec")))
        put(tool("move_clip", "מזיז קליפ למיקום אחר ברצף.", mapOf("clip" to int("מאינדקס"), "to" to int("לאינדקס")), listOf("clip", "to")))
        put(tool("duplicate_clip", "משכפל קליפ (העותק נכנס מיד אחריו).", mapOf("clip" to int("אינדקס")), listOf("clip")))
        put(tool("set_clip_props", "משנה מאפיינים של קליפ אחד או יותר. שלח רק את השדות לשינוי.",
            mapOf(
                "clips" to clipsProp,
                "speed" to num("מהירות 0.1..4"),
                "volume" to num("עוצמה 0..2"),
                "filter" to str("פילטר", FILTERS.keys),
                "filter_strength" to num("עוצמת פילטר 0..1"),
                "brightness" to num("-1..1"), "contrast" to num("-1..1"), "saturation" to num("-100..100"),
                "warmth" to num("-1..1"), "vignette" to num("0..1"),
                "rotation" to int("0/90/180/270"), "flip_h" to bool("היפוך אופקי"), "flip_v" to bool("היפוך אנכי"),
                "crop_l" to num("חיתוך שמאל 0..0.45"), "crop_t" to num("למעלה"), "crop_r" to num("ימין"), "crop_b" to num("למטה"),
                "ken_burns" to str("תנועת מצלמה", KEN_BURNS),
                "transition_in" to str("מעבר בכניסה לקליפ (מהקליפ הקודם)", TRANSITIONS.keys),
                "transition_ms" to int("משך מעבר 200..2000"),
                "audio_fade_in_ms" to int("פייד-אין לשמע"), "audio_fade_out_ms" to int("פייד-אאוט לשמע"),
                "reversed" to bool("הפוך (אחורה)"), "denoise" to bool("ניקוי רעשים"),
            ), listOf("clips")))
        put(tool("add_text", "מוסיף טקסט/כותרת על המסך.", textProps, listOf("text")))
        put(tool("update_text", "מעדכן טקסט או כתובית קיימים לפי id.", textProps + ("id" to str("מזהה")), listOf("id")))
        put(tool("delete_texts", "מוחק טקסטים: לפי ids, או את כל סוג מסוים.",
            mapOf("ids" to arr(JSONObject().put("type", "string"), "מזהים"), "kind" to str("all/text/caption", listOf("all", "text", "caption")))))
        put(tool("generate_captions", "יוצר כתוביות אוטומטיות מהדיבור (זיהוי דיבור על המכשיר). מחזיר את התמליל עם זמנים. לוקח זמן.",
            mapOf("language" to str("שפת הדיבור", listOf("he-IL", "en-US")), "clips" to clipsProp)))
        put(tool("set_captions", "מחליף את כל הכתוביות ברשימה חדשה (לתרגום, קיצור, תיקון, פיצול).",
            mapOf("captions" to arr(JSONObject().put("type", "object").put("properties", JSONObject()
                .put("start_sec", JSONObject().put("type", "number")).put("end_sec", JSONObject().put("type", "number"))
                .put("text", JSONObject().put("type", "string"))).put("required", JSONArray(listOf("start_sec", "end_sec", "text"))), "כתוביות בזמני פלט")),
            listOf("captions")))
        put(tool("set_caption_style", "קובע את סגנון הכתוביות.", mapOf("style" to str("סגנון", CAPTION_STYLES)), listOf("style")))
        put(tool("add_sticker", "מוסיף סטיקר אימוג'י.",
            mapOf("emoji" to str("אימוג'י"), "start_sec" to num("התחלה"), "end_sec" to num("סוף"), "x" to num("-1..1"), "y" to num("-1..1 (1=למעלה)"),
                "scale" to num("רוחב כשבר מרוחב המסגרת 0.05..1"), "rotation" to num("מעלות")), listOf("emoji")))
        put(tool("add_overlay_from_clip", "יוצר שכבת תמונה-בתוך-תמונה (PiP) מקובץ של קליפ קיים.",
            mapOf("clip" to int("אינדקס קליפ מקור"), "start_sec" to num("התחלה (פלט)"), "end_sec" to num("סוף (פלט)"),
                "source_sec" to num("נקודת התחלה בקובץ"), "x" to num("-1..1"), "y" to num("-1..1"), "scale" to num("0.1..1")), listOf("clip")))
        put(tool("update_overlay", "מעדכן שכבה/סטיקר לפי id.",
            mapOf("id" to str("מזהה"), "start_sec" to num("התחלה"), "end_sec" to num("סוף"), "x" to num("-1..1"), "y" to num("-1..1"),
                "scale" to num("0.05..1"), "rotation" to num("מעלות"), "opacity" to num("0..1"), "volume" to num("0..1")), listOf("id")))
        put(tool("delete_overlays", "מוחק שכבות/סטיקרים לפי ids (או all=true).",
            mapOf("ids" to arr(JSONObject().put("type", "string"), "מזהים"), "all" to bool("הכל"))))
        put(tool("update_audio", "מעדכן ערוץ שמע (מוזיקה/קריינות) לפי id.",
            mapOf("id" to str("מזהה"), "volume" to num("0..1"), "fade_in_ms" to int("פייד-אין"), "fade_out_ms" to int("פייד-אאוט"),
                "loop" to bool("לופ"), "start_sec" to num("מיקום בציר (פלט)"), "source_start_sec" to num("התחלה בקובץ"), "source_end_sec" to num("סוף בקובץ (0=עד הסוף)")), listOf("id")))
        put(tool("delete_audio", "מוחק ערוצי שמע לפי ids (או all=true).",
            mapOf("ids" to arr(JSONObject().put("type", "string"), "מזהים"), "all" to bool("הכל"))))
        put(tool("beat_sync", "מזהה ביטים במוזיקה וחותך את הקליפים כך שהמעברים ייפלו על הביט. לוקח זמן.",
            mapOf("audio_id" to str("מזהה ערוץ מוזיקה (ברירת מחדל: הראשון)"), "beats_per_cut" to int("0 = רק יישור סופי קליפים; N = חיתוך כל N ביטים"))))
        put(tool("set_canvas", "הגדרות קנבס/פורמט.",
            mapOf("aspect" to str("יחס", ASPECTS), "fill" to bool("true=מילוי (חיתוך), false=התאמה (פסים)"),
                "background" to str("רקע כשלא ממלא", listOf("black", "white", "color", "blur")), "background_color" to str("hex"),
                "fade_in_out" to bool("פייד לשחור בהתחלה ובסוף"), "duck_music" to bool("הנמכת מוזיקה מתחת לדיבור"))))
        put(tool("set_export_settings", "הגדרות ייצוא.",
            mapOf("quality" to int("480/720/1080/1440/2160"), "fps" to int("24/30/60"), "bitrate_mbps" to int("0=אוטומטי, 8/16/32"))))
        put(tool("remove_silence", "מסיר קטעי שקט מהקליפים (ניתוח שמע אמיתי). מזיז כתוביות בהתאם. לוקח זמן.",
            mapOf("clips" to clipsProp, "min_silence_ms" to int("אורך שקט מינימלי להסרה, ברירת מחדל 700"))))
        put(tool("split_scenes", "מזהה מעברי סצנה בקליפ ומפצל אותו. לוקח זמן.", mapOf("clip" to int("אינדקס")), listOf("clip")))
        put(tool("highlights", "בונה תקציר מהרגעים החזקים (קול + תנועה) מכל הקליפים. מחליף את רצף הקליפים.",
            mapOf("target_sec" to num("אורך יעד בשניות")), listOf("target_sec")))
        put(tool("playback", "שליטה בנגן התצוגה המקדימה.",
            mapOf("action" to str("פעולה", listOf("play", "pause", "seek")), "time_sec" to num("זמן פלט ל-seek")), listOf("action")))
        put(tool("undo", "מבטל את הפעולה האחרונה."))
        put(tool("export", "מייצא את הסרטון לגלריה עם הגדרות הייצוא הנוכחיות."))
    }

    private fun s(ms: Long) = "%.2f".format(ms / 1000f)

    /** Full project description (includes caption transcript for content-based editing). */
    fun describe(p: Project, playheadMs: Long, selection: String?): String {
        val sb = StringBuilder()
        sb.append("פרויקט \"${p.name}\" | אורך ${s(p.totalMs)}ש' | יחס ${p.aspect} | ${if (p.fill) "מילוי" else "התאמה, רקע ${p.background}"} | ")
        sb.append("ייצוא ${p.quality}p ${p.fps}fps ${if (p.bitrateMbps == 0) "קצב אוטומטי" else "${p.bitrateMbps}Mbps"} | פייד ${p.fadeInOut} | הנמכת מוזיקה ${p.duckMusic}\n")
        sb.append("סמן הניגון: ${s(playheadMs)}ש'${selection?.let { " | נבחר: $it" } ?: ""}\n")
        sb.append("קליפים (${p.clips.size}):\n")
        var acc = 0L
        p.clips.forEachIndexed { i, c ->
            sb.append("[$i] id=${c.id} ${if (c.type == "image") "תמונה" else "וידאו"} \"${c.name}\" פלט ${s(acc)}–${s(acc + c.durationMs)} | מקור ${s(c.startMs)}–${s(c.endMs)} מתוך ${s(c.sourceDurationMs)}")
            if (c.speed != 1f) sb.append(" | מהירות ${c.speed}")
            if (c.volume != 1f) sb.append(" | עוצמה ${c.volume}")
            if (c.filter != "none") sb.append(" | פילטר ${c.filter}(${c.filterStrength})")
            if (c.brightness != 0f || c.contrast != 0f || c.saturation != 0f || c.warmth != 0f || c.vignette != 0f)
                sb.append(" | התאמות b=${c.brightness} c=${c.contrast} s=${c.saturation} w=${c.warmth} v=${c.vignette}")
            if (c.rotation != 0 || c.flipH || c.flipV) sb.append(" | סיבוב ${c.rotation} היפוך ${c.flipH}/${c.flipV}")
            if (c.cropL + c.cropT + c.cropR + c.cropB > 0f) sb.append(" | חיתוך מסגרת ${c.cropL},${c.cropT},${c.cropR},${c.cropB}")
            if (c.kenBurns != "none") sb.append(" | קן ברנס ${c.kenBurns}")
            if (c.transitionIn != "none") sb.append(" | מעבר ${c.transitionIn} ${c.transitionMs}ms")
            if (c.reversed) sb.append(" | הפוך")
            if (c.denoise) sb.append(" | ניקוי רעשים")
            sb.append(" | ${c.width}x${c.height}${if (c.type == "video") (if (c.hasAudio) " עם שמע" else " בלי שמע") else ""}\n")
            acc += c.durationMs
        }
        val texts = p.texts.filter { it.kind != "caption" }
        if (texts.isNotEmpty()) {
            sb.append("טקסטים:\n")
            texts.forEach { t ->
                sb.append("- id=${t.id} \"${t.text}\" ${s(t.startMs)}–${s(t.endMs)} pos(${"%.2f".format(t.x)},${"%.2f".format(t.y)}) size ${t.size} ${ProjectOps.colorHex(t.color)} font ${t.font}${if (t.animation != "none") " anim ${t.animation}" else ""}\n")
            }
        }
        val caps = p.texts.filter { it.kind == "caption" }.sortedBy { it.startMs }
        if (caps.isNotEmpty()) {
            sb.append("כתוביות / תמליל (${caps.size}, סגנון ${p.captionStyle}):\n")
            caps.take(400).forEach { sb.append("- id=${it.id} ${s(it.startMs)}–${s(it.endMs)}: ${it.text}\n") }
        } else sb.append("אין כתוביות (אפשר ליצור תמליל עם generate_captions).\n")
        if (p.overlays.isNotEmpty()) {
            sb.append("שכבות:\n")
            p.overlays.forEach { o ->
                sb.append("- id=${o.id} ${o.kind}${if (o.kind == "sticker") " ${o.emoji}" else " \"${o.name}\""} ${s(o.startMs)}–${s(o.endMs)} pos(${"%.2f".format(o.x)},${"%.2f".format(o.y)}) scale ${o.scale} rot ${o.rotation} opacity ${o.opacity}\n")
            }
        }
        if (p.audios.isNotEmpty()) {
            sb.append("שמע:\n")
            p.audios.forEach { a ->
                sb.append("- id=${a.id} ${a.kind} \"${a.name}\" מתחיל ${s(a.startMs)} מקור ${s(a.sourceStartMs)}–${if (a.sourceEndMs > 0) s(a.sourceEndMs) else "סוף"} (${s(a.sourceDurationMs)}) עוצמה ${a.volume} פייד ${a.fadeInMs}/${a.fadeOutMs} לופ ${a.loop}\n")
            }
        }
        return sb.toString()
    }

    /** Short clip list appended to structural tool results so Claude knows the new indices. */
    fun clipsBrief(p: Project): String {
        val sb = StringBuilder("קליפים כעת (${p.clips.size}, אורך ${s(p.totalMs)}ש'): ")
        var acc = 0L
        p.clips.forEachIndexed { i, c -> sb.append("[$i] ${s(acc)}–${s(acc + c.durationMs)}; "); acc += c.durationMs }
        return sb.toString()
    }
}
