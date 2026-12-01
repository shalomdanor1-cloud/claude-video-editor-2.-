package com.claude.videoeditor.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/**
 * Speech in/out: Android SpeechRecognizer (live partial results) + TextToSpeech.
 * Must be used from the main thread.
 */
class VoiceController(private val context: Context) {

    var listening by mutableStateOf(false)
        private set
    var speaking by mutableStateOf(false)
        private set
    var partial by mutableStateOf("")
        private set
    var level by mutableFloatStateOf(0f)
        private set
    var ttsReady by mutableStateOf(false)
        private set
    var ttsHebrew by mutableStateOf(true)
        private set

    var language = "he-IL"
    var speechRate = 1.0f

    /** Final recognized text. */
    var onResult: (String) -> Unit = {}
    /** Recognition error (Hebrew message, and whether it was just "nothing heard"). */
    var onError: (String, Boolean) -> Unit = { _, _ -> }
    /** Called on the main thread when an utterance finished (or was stopped). */
    var onSpeakDone: () -> Unit = {}

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var pendingSpeak: String? = null
    private var utteranceSeq = 0

    val recognitionAvailable: Boolean
        get() = try { SpeechRecognizer.isRecognitionAvailable(context) } catch (e: Exception) { false }

    private fun ensureTts() {
        if (tts != null) return
        tts = TextToSpeech(context) { status ->
            main.post {
                if (status == TextToSpeech.SUCCESS) {
                    val t = tts ?: return@post
                    val r = t.setLanguage(Locale.forLanguageTag(language))
                    ttsHebrew = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
                    t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) { main.post { speaking = true } }
                        override fun onDone(utteranceId: String?) { main.post { finishedSpeaking(utteranceId) } }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) { main.post { finishedSpeaking(utteranceId) } }
                        override fun onError(utteranceId: String?, errorCode: Int) { main.post { finishedSpeaking(utteranceId) } }
                        override fun onStop(utteranceId: String?, interrupted: Boolean) { main.post { finishedSpeaking(utteranceId) } }
                    })
                    ttsReady = true
                    pendingSpeak?.let { pendingSpeak = null; speak(it) }
                } else {
                    ttsReady = false
                    pendingSpeak = null
                    onSpeakDone()
                }
            }
        }
    }

    private fun finishedSpeaking(id: String?) {
        if (id != "u$utteranceSeq") return
        if (!speaking) return
        speaking = false
        onSpeakDone()
    }

    /** Pre-initialize TTS so the first reply is not delayed. */
    fun warmUp() = ensureTts()

    fun speak(text: String) {
        val clean = cleanForSpeech(text)
        if (clean.isBlank()) { onSpeakDone(); return }
        if (listening) cancelListening()
        ensureTts()
        val t = tts
        if (t == null || !ttsReady) { pendingSpeak = clean; return }
        t.setLanguage(Locale.forLanguageTag(language))
        t.setSpeechRate(speechRate)
        utteranceSeq++
        speaking = true
        val chunks = clean.chunked(3500)
        chunks.forEachIndexed { i, c ->
            t.speak(c, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null,
                if (i == chunks.lastIndex) "u$utteranceSeq" else "p$utteranceSeq-$i")
        }
    }

    fun stopSpeaking() {
        pendingSpeak = null
        if (speaking) {
            speaking = false
            tts?.stop()
        }
    }

    fun startListening() {
        stopSpeaking()
        if (!recognitionAvailable) {
            onError("זיהוי דיבור לא זמין במכשיר. התקן/עדכן את אפליקציית Google ואת 'שירותי דיבור של Google'.", false)
            return
        }
        val r = recognizer ?: SpeechRecognizer.createSpeechRecognizer(context).also { recognizer = it }
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { listening = true; partial = "" }
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) { level = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { level = 0f }
            override fun onError(error: Int) {
                listening = false; level = 0f
                val noSpeech = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "לא שמעתי כלום"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "צריך הרשאת מיקרופון"
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "בעיית רשת בזיהוי הדיבור"
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "מזהה הדיבור עסוק, נסה שוב"
                    SpeechRecognizer.ERROR_AUDIO -> "שגיאת מיקרופון"
                    12, 13 -> "שפת הזיהוי (עברית) לא נתמכת/לא הורדה במכשיר"
                    else -> "שגיאת זיהוי דיבור ($error)"
                }
                if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT) {
                    try { recognizer?.destroy() } catch (_: Exception) {}
                    recognizer = null
                }
                onError(msg, noSpeech)
            }
            override fun onResults(results: Bundle?) {
                listening = false; level = 0f
                val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                partial = text
                if (text.isBlank()) onError("לא שמעתי כלום", true) else onResult(text)
            }
            override fun onPartialResults(partialResults: Bundle?) {
                partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let { if (it.isNotBlank()) partial = it }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, language)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, language)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        }
        try {
            partial = ""
            listening = true
            r.startListening(intent)
        } catch (e: Exception) {
            listening = false
            onError("לא ניתן להפעיל זיהוי דיבור: ${e.message}", false)
        }
    }

    fun stopListening() {
        if (listening) {
            try { recognizer?.stopListening() } catch (_: Exception) {}
        }
    }

    fun cancelListening() {
        try { recognizer?.cancel() } catch (_: Exception) {}
        listening = false; level = 0f
    }

    fun release() {
        try { recognizer?.destroy() } catch (_: Exception) {}
        recognizer = null
        try { tts?.stop(); tts?.shutdown() } catch (_: Exception) {}
        tts = null
    }

    companion object {
        /** Strips markdown/emoji so TTS reads naturally. */
        fun cleanForSpeech(s: String): String = s
            .replace(Regex("```[\\s\\S]*?```"), " ")
            .replace(Regex("[*_#`>|~]"), " ")
            .replace(Regex("[\\x{1F000}-\\x{1FAFF}\\x{2600}-\\x{27BF}\\x{2B00}-\\x{2BFF}\\x{FE0F}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(1200)
    }
}
