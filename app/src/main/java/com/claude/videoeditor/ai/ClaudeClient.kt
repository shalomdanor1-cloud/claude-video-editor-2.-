package com.claude.videoeditor.ai

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A chat line. role: user | assistant | tool | error | info */
data class ChatMsg(val role: String, val text: String, val id: Long = System.nanoTime()) {
    val fromUser: Boolean get() = role == "user"
}

class ClaudeApiException(message: String) : Exception(message)

/** Minimal Anthropic Messages API client (blocking — call from Dispatchers.IO). */
class ClaudeClient(private val apiKey: String, private val model: String) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(240, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .build()

    fun send(system: String, tools: JSONArray, messages: JSONArray, maxTokens: Int = 4096): JSONObject {
        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", maxTokens)
            .put("system", system)
            .put("tools", tools)
            .put("messages", messages)
        val req = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", apiKey)
            .header("anthropic-version", "2023-06-01")
            .header("content-type", "application/json")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        var lastErr: Exception? = null
        for (attempt in 0 until 3) {
            try {
                http.newCall(req).execute().use { resp ->
                    val txt = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) return JSONObject(txt)
                    val msg = try { JSONObject(txt).getJSONObject("error").getString("message") } catch (e: Exception) { txt.take(300) }
                    when (resp.code) {
                        401 -> throw ClaudeApiException("מפתח ה-API לא תקין (401). בדוק אותו בהגדרות.")
                        403 -> throw ClaudeApiException("אין הרשאה (403): $msg")
                        404 -> throw ClaudeApiException("המודל '$model' לא נמצא (404). בחר מודל אחר בהגדרות.")
                        400 -> throw ClaudeApiException("בקשה לא תקינה (400): $msg")
                        429, 500, 502, 503, 529 -> {
                            lastErr = ClaudeApiException(if (resp.code == 429) "יותר מדי בקשות / חריגה ממכסה (429): $msg" else "השרת עמוס (${resp.code}), נסה שוב")
                            Thread.sleep(1500L * (attempt + 1))
                        }
                        else -> throw ClaudeApiException("שגיאת API (${resp.code}): $msg")
                    }
                }
            } catch (e: IOException) {
                lastErr = ClaudeApiException("אין חיבור לשרת של Claude: ${e.message}")
                Thread.sleep(1000L * (attempt + 1))
            }
        }
        throw lastErr ?: ClaudeApiException("שגיאה לא ידועה")
    }

    companion object {
        val MODELS = listOf(
            "claude-sonnet-5-5" to "Sonnet 5.5 (מאוזן)",
            "claude-opus-5-5" to "Opus 5.5 (החכם ביותר)",
            "claude-haiku-5-5" to "Haiku 5.5 (מהיר וזול)",
        )

        val SYSTEM_PROMPT = """
אתה Claude, עורך וידאו מקצועי ומנוסה שפועל בתוך האפליקציה "Claude Studio" לאנדרואיד. אתה עורך בפועל באמצעות כלים.
עקרונות:
- בכל בקשה מקבלים את מצב הפרויקט: קליפים (אינדקס מ-0 לפי הסדר בציר הזמן), טקסטים, כתוביות (עם תמליל וזמנים), שכבות, ערוצי שמע והגדרות.
- זמני "output"/"פלט" = שניות בסרטון הסופי. זמני "source"/"מקור" = שניות בתוך קובץ המקור של הקליפ.
- כדי לראות מה קורה בווידאו קרא ל-get_frames עם זמני פלט. כדי לערוך לפי תוכן הדיבור השתמש בתמליל הכתוביות; אם אין כתוביות, קרא ל-generate_captions כדי לקבל תמליל.
- "לחתוך את החלק שבו מדברים על X" = מצא בתמליל את זמני הפלט וקרא ל-delete_range (זה גם מזיז כתוביות וטקסטים בהתאם).
- לתרגום/קיצור כתוביות השתמש ב-set_captions עם הרשימה המלאה החדשה.
- כלים ארוכים (כתוביות, הסרת שקטים, סצנות, ביטים, תקציר) רצים באמת ומחזירים תוצאה; אחרי שינוי מבני האינדקסים של הקליפים משתנים — הסתמך על התוצאה שחזרה.
- לבקשות לרשתות: טיקטוק/רילס/שורטס → aspect 9:16; יוטיוב → 16:9; אינסטגרם פיד → 4:5 או 1:1.
- אם המשתמש רק שואל שאלה, ענה בלי כלים. אם הבקשה עמומה, בצע את הפרשנות הסבירה ביותר והסבר בקצרה.
- התשובה הסופית: עברית, קצרה וטבעית (1–3 משפטים), בלי Markdown, כי היא גם מוקראת בקול.
""".trimIndent()
    }
}
