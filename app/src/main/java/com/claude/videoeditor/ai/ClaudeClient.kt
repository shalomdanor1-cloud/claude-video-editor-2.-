package com.claude.videoeditor.ai

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class ChatMsg(val fromUser: Boolean, val text: String)

data class ClaudeReply(val text: String, val operations: JSONArray?)

class ClaudeClient(private val apiKey: String, private val model: String) {

    private val http = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    /**
     * [frames] = list of (label, base64 jpeg). Blocking; call off the main thread.
     */
    fun ask(history: List<ChatMsg>, projectDescription: String, frames: List<Pair<String, String>>, instruction: String): ClaudeReply {
        val messages = JSONArray()
        // previous turns as plain text (must alternate and start with user)
        val trimmed = history.takeLast(12).dropWhile { !it.fromUser }
        var lastRole = ""
        for (m in trimmed) {
            val role = if (m.fromUser) "user" else "assistant"
            if (role == lastRole) continue
            messages.put(JSONObject().put("role", role).put("content", m.text))
            lastRole = role
        }
        if (lastRole == "user") messages.remove(messages.length() - 1)

        val content = JSONArray()
        for ((label, b64) in frames) {
            content.put(JSONObject().put("type", "text").put("text", label))
            content.put(
                JSONObject().put("type", "image").put(
                    "source",
                    JSONObject().put("type", "base64").put("media_type", "image/jpeg").put("data", b64)
                )
            )
        }
        content.put(JSONObject().put("type", "text").put("text", "מצב הפרויקט הנוכחי:\n$projectDescription\n\nבקשת המשתמש: $instruction"))
        messages.put(JSONObject().put("role", "user").put("content", content))

        val body = JSONObject()
            .put("model", model)
            .put("max_tokens", 4096)
            .put("system", SYSTEM_PROMPT)
            .put("tools", JSONArray().put(EditTools.schema()))
            .put("messages", messages)

        val req = Request.Builder()
            .url("https://api.anthropic.com/v1/messages")
            .header("x-api-key", apiKey)
            .header("anthropic-version", "2023-06-01")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()

        http.newCall(req).execute().use { resp ->
            val txt = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val msg = try { JSONObject(txt).getJSONObject("error").getString("message") } catch (e: Exception) { txt.take(300) }
                throw RuntimeException("שגיאת API (${resp.code}): $msg")
            }
            val json = JSONObject(txt)
            val blocks = json.getJSONArray("content")
            val sb = StringBuilder()
            var ops: JSONArray? = null
            for (i in 0 until blocks.length()) {
                val b = blocks.getJSONObject(i)
                when (b.getString("type")) {
                    "text" -> sb.append(b.getString("text")).append('\n')
                    "tool_use" -> if (b.getString("name") == EditTools.NAME) {
                        val input = b.getJSONObject("input")
                        ops = input.optJSONArray("operations")
                        input.optString("summary").takeIf { it.isNotBlank() }?.let { sb.append(it).append('\n') }
                    }
                }
            }
            return ClaudeReply(sb.toString().trim(), ops)
        }
    }

    companion object {
        val SYSTEM_PROMPT = """
אתה Claude, עורך וידאו מקצועי שמשולב בתוך אפליקציית עריכת וידאו לאנדרואיד.
אתה מקבל את מצב הפרויקט (רשימת קליפים לפי סדר בציר הזמן, אינדקסים מ-0), תמונות מהקליפים, ובקשה מהמשתמש.
כדי לבצע שינויים בסרטון, קרא לכלי apply_edits עם רשימת פעולות. הפעולות מבוצעות לפי הסדר, ואינדקסים מתייחסים למצב אחרי הפעולה הקודמת.
- זמני trim ו-split הם בשניות של קובץ המקור (source).
- זמני טקסט הם בשניות של הסרטון הסופי (output timeline).
- כשמבקשים "סרטון לטיקטוק/רילס/שורטס" – הגדר aspect 9:16.
- כשמבקשים לקצר/להדק – שקול remove_silence או highlights.
- אם המשתמש שואל שאלה בלבד (בלי בקשת שינוי), ענה בטקסט בלי לקרוא לכלי.
ענה תמיד בעברית, בקצרה, ותאר מה עשית.
""".trimIndent()
    }
}
