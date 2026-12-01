package com.claude.videoeditor.ai

import com.claude.videoeditor.model.FILTERS
import com.claude.videoeditor.model.TRANSITIONS

/** Offline Hebrew (and basic English) command parser: lets the app act and talk without an API key. */
sealed class Cmd {
    data object Undo : Cmd()
    data object Redo : Cmd()
    data object Play : Cmd()
    data object Pause : Cmd()
    data object Split : Cmd()
    data object Delete : Cmd()
    data object Duplicate : Cmd()
    data object Export : Cmd()
    data object RemoveSilence : Cmd()
    data object SplitScenes : Cmd()
    data object Help : Cmd()
    data object StopConversation : Cmd()
    data object GoStart : Cmd()
    data object GoEnd : Cmd()
    data object Mute : Cmd()
    data object Unmute : Cmd()
    data object Rotate : Cmd()
    data object Mirror : Cmd()
    data object Fade : Cmd()
    data object DeleteCaptions : Cmd()
    data object Fullscreen : Cmd()
    data class Speed(val value: Float) : Cmd()
    data class Filter(val key: String, val all: Boolean) : Cmd()
    data class Captions(val lang: String) : Cmd()
    data class Aspect(val value: String) : Cmd()
    data class Highlights(val seconds: Int) : Cmd()
    data class AddText(val text: String) : Cmd()
    data class Volume(val up: Boolean) : Cmd()
    data class Transition(val key: String, val all: Boolean) : Cmd()
    data class KenBurns(val key: String) : Cmd()
    data class Seek(val seconds: Float) : Cmd()
}

object LocalCommands {

    private val NUM_WORDS = mapOf(
        "אחד" to 1f, "אחת" to 1f, "שתיים" to 2f, "שניים" to 2f, "שתי" to 2f, "שני" to 2f, "שלוש" to 3f, "שלושה" to 3f,
        "ארבע" to 4f, "ארבעה" to 4f, "חמש" to 5f, "חמישה" to 5f, "שש" to 6f, "עשר" to 10f, "עשרים" to 20f, "שלושים" to 30f,
        "חצי" to 0.5f, "רבע" to 0.25f, "שישים" to 60f, "דקה" to 60f,
    )
    private val FILLERS = setOf("בבקשה", "תעשה", "תעשי", "את", "זה", "עכשיו", "רגע", "אפשר", "תוכל", "תוכלי", "קלוד", "claude", "יאללה", "לי", "פה", "כאן", "של", "על", "הקליפ", "בקליפ", "הסרטון", "לסרטון", "please")

    fun normalize(s: String): String = s.lowercase()
        .replace(Regex("[\\u0591-\\u05C7]"), "")
        .replace(Regex("[\"'׳״.,!?;:()\\-]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    /** Parses a number written as digits or Hebrew words ("פי 2", "פי שתיים", "פי חצי", "1.5"). */
    fun number(s: String): Float? {
        Regex("(\\d+(?:\\.\\d+)?)").find(s)?.let { return it.value.toFloatOrNull() }
        val words = s.split(" ")
        var v: Float? = null
        for (w in words) {
            val n = NUM_WORDS[w] ?: NUM_WORDS[w.removePrefix("ו")] ?: NUM_WORDS[w.removePrefix("ל")] ?: continue
            val cur = v
            v = if (cur == null) n else if (n < 1f) cur + n else n
        }
        return v
    }

    private fun has(t: String, vararg keys: String) = keys.any { t.contains(it) }

    /**
     * [strict] = an API key exists: only accept short, unambiguous commands; everything else goes to Claude.
     */
    fun parse(raw: String, strict: Boolean): Cmd? {
        val t = normalize(raw)
        if (t.isBlank()) return null
        val words = t.split(" ").filter { it !in FILLERS }
        if (strict && words.size > 5) return null
        val first = words.firstOrNull() ?: return null

        // conversation control
        if (has(t, "סיים שיחה", "סיום שיחה", "תפסיק להקשיב", "עצור שיחה", "ביי", "להתראות", "זהו תודה")) return Cmd.StopConversation
        if (has(t, "עזרה", "מה אתה יודע", "מה אפשר להגיד", "איזה פקודות", "help")) return Cmd.Help

        // undo / redo
        if (first in setOf("בטל", "תבטל", "undo", "אנדו") && !has(t, "כתובי", "השתק")) return Cmd.Undo
        if (has(t, "שחזר", "בצע שוב", "תחזיר את", "redo")) return Cmd.Redo

        // captions
        if (has(t, "כתובי", "סאבטייטל", "תמליל", "subtitles", "captions")) {
            if (has(t, "מחק", "הסר", "תמחק", "תוריד", "בטל")) return Cmd.DeleteCaptions
            return Cmd.Captions(if (has(t, "אנגלית", "english")) "en-US" else "he-IL")
        }
        // smart tools
        if (has(t, "שקט", "שתיקות", "silence")) return Cmd.RemoveSilence
        if (has(t, "סצנ", "scenes")) return Cmd.SplitScenes
        if (has(t, "תקציר", "היילייט", "הייליט", "highlights", "רגעים החזקים")) return Cmd.Highlights(number(t)?.toInt()?.takeIf { it in 5..300 } ?: 30)

        // aspect / format
        if (has(t, "9 על 16", "9:16", "9 16", "טיקטוק", "tiktok", "רילס", "reels", "שורטס", "shorts", "אנכי", "סטורי")) return Cmd.Aspect("9:16")
        if (has(t, "16 על 9", "16:9", "16 9", "יוטיוב", "youtube", "אופקי", "רוחבי")) return Cmd.Aspect("16:9")
        if (has(t, "21 על 9", "21:9", "סינמסקופ", "קולנועי רחב")) return Cmd.Aspect("21:9")
        if (has(t, "1 על 1", "1:1", "ריבוע", "מרובע", "אחד על אחד")) return Cmd.Aspect("1:1")
        if (has(t, "4 על 5", "4:5", "ארבע על חמש")) return Cmd.Aspect("4:5")
        if (has(t, "יחס מקורי", "פורמט מקורי")) return Cmd.Aspect("original")

        // export
        if (first in setOf("ייצא", "יצא", "תייצא", "export") || has(t, "שמור לגלריה", "שמור סרטון", "תשמור את הסרטון", "ייצוא")) return Cmd.Export

        // speed
        if (has(t, "מהירות", "פי ", "האט", "תאט", "הילוך איטי", "סלואו", "slow", "האץ", "תאיץ", "מהר יותר", "speed")) {
            if (has(t, "רגיל")) return Cmd.Speed(1f)
            val n = number(t)
            if (n != null && n in 0.1f..8f) return Cmd.Speed(n.coerceIn(0.1f, 4f))
            if (has(t, "האט", "תאט", "איטי", "סלואו", "slow")) return Cmd.Speed(0.5f)
            if (has(t, "האץ", "תאיץ", "מהר")) return Cmd.Speed(2f)
        }

        // filters
        val all = has(t, "לכל", "הכל", "כולם", "כל הקליפים")
        if (has(t, "בלי פילטר", "הסר פילטר", "מחק פילטר", "בטל פילטר", "מקורי")) return Cmd.Filter("none", all)
        for ((k, label) in FILTERS) {
            if (k == "none") continue
            val l = normalize(label)
            if ((if (l.length <= 2) words.contains(l) else t.contains(l)) || t.contains(k.replace('_', ' '))) {
                if (has(t, "פילטר", "פלטר", "סגנון", "צבע", "תעשה", "תהפוך", "filter") || words.size <= 2) return Cmd.Filter(k, all)
            }
        }
        if (has(t, "שחור לבן", "שחור ולבן")) return Cmd.Filter("bw", all)

        // transitions
        if (has(t, "מעבר", "מעברים", "transition")) {
            val key = TRANSITIONS.entries.firstOrNull { (k, l) -> k != "none" && (t.contains(normalize(l).replace(" ←", "").replace(" →", "").replace(" ↑", "")) || t.contains(k)) }?.key ?: "fade"
            if (has(t, "בלי", "הסר", "מחק")) return Cmd.Transition("none", true)
            return Cmd.Transition(key, all || has(t, "מעברים"))
        }

        // playback
        if (first in setOf("נגן", "תנגן", "הפעל", "תפעיל", "play", "המשך") || has(t, "תראה לי", "בוא נראה")) return Cmd.Play
        if (first in setOf("עצור", "תעצור", "השהה", "השהיה", "pause", "stop", "די", "סטופ")) return Cmd.Pause
        if (has(t, "להתחלה", "לתחילת", "מההתחלה")) return Cmd.GoStart
        if (has(t, "לסוף")) return Cmd.GoEnd
        if (has(t, "קפוץ ל", "לך ל", "עבור ל", "שנייה ")) number(t)?.let { return Cmd.Seek(it) }
        if (has(t, "מסך מלא", "fullscreen")) return Cmd.Fullscreen

        // clip edits
        if (first in setOf("פצל", "תפצל", "חתוך", "תחתוך", "split", "cut", "גזור", "תגזור") || has(t, "חתוך כאן", "פצל כאן")) return Cmd.Split
        if (first in setOf("מחק", "תמחק", "delete", "הסר", "תסיר", "תוריד")) return Cmd.Delete
        if (first in setOf("שכפל", "תשכפל", "duplicate")) return Cmd.Duplicate
        if (has(t, "בטל השתקה", "תחזיר את הקול", "החזר קול")) return Cmd.Unmute
        if (has(t, "השתק", "תשתיק", "בלי קול", "mute")) return Cmd.Mute
        if (has(t, "הגבר", "תגביר", "חזק יותר", "יותר חזק", "louder")) return Cmd.Volume(true)
        if (has(t, "הנמך", "תנמיך", "חלש יותר", "יותר חלש", "quieter")) return Cmd.Volume(false)
        if (has(t, "סובב", "תסובב", "rotate")) return Cmd.Rotate
        if (has(t, "מראה", "שיקוף", "mirror", "flip")) return Cmd.Mirror
        if (has(t, "פייד", "דהייה", "fade")) return Cmd.Fade
        if (has(t, "זום אין", "התקרבות", "zoom in", "קן ברנס", "ken burns")) return Cmd.KenBurns("zoom_in")
        if (has(t, "זום אאוט", "התרחקות", "zoom out")) return Cmd.KenBurns("zoom_out")

        // text: "כתוב שלום", "הוסף טקסט שלום עולם", "טקסט שלום"
        val m = Regex("^(?:תכתוב|כתוב|הוסף טקסט|תוסיף טקסט|טקסט|כותרת|הוסף כותרת|תוסיף כותרת)\\s+(.+)$").find(raw.trim().replace(Regex("[\\u0591-\\u05C7]"), ""))
        if (m != null) return Cmd.AddText(m.groupValues[1].trim().trim('"', '\'', '״'))
        return null
    }

    const val HELP = "אפשר להגיד: חתוך כאן, מחק, שכפל, בטל, שחזר, נגן, עצור, להתחלה, מהירות פי 2, הילוך איטי, פילטר קולנועי, שחור לבן, " +
        "הוסף כתוביות, מחק כתוביות, הסר שקטים, חלק לסצנות, תקציר של 30 שניות, יחס 9 על 16, ריבוע, הוסף מעברים, " +
        "סובב, מראה, השתק, הגבר, כתוב ואחריו טקסט, ייצא. עם מפתח API אפשר לבקש כל דבר במילים חופשיות."
}
