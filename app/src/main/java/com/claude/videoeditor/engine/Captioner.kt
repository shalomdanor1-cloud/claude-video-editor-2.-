package com.claude.videoeditor.engine

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognitionSupport
import android.speech.RecognitionSupportCallback
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.claude.videoeditor.model.Caption
import com.claude.videoeditor.model.Clip
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * CONTRACT (engine owner implements): speech-to-text for a clip's audio, on device where possible.
 * Returns caption segments in SOURCE time of the clip (within clip.startMs..clip.endMs), ideally short (<= ~6 words / 2.5s each).
 * Must be safe to call from a background coroutine. Never throws; returns empty list on failure and reports via [onStatus].
 *
 * How it works: the clip audio is decoded to 16 kHz mono PCM, split into utterances at silences (<= ~5 s each), and every
 * utterance is streamed to [SpeechRecognizer] through a pipe ([RecognizerIntent.EXTRA_AUDIO_SOURCE], Android 13+).
 * The on-device recognizer is preferred (private, offline); the default recognition service is used as a fallback.
 * Each utterance's text is split into <= 6-word pieces with timing proportional to text length.
 */
object Captioner {

    private const val RATE = 16_000

    /** True when file transcription can work on this device (Android 13+ and some recognition service present). */
    fun isAvailable(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        return try {
            SpeechRecognizer.isOnDeviceRecognitionAvailable(context) || SpeechRecognizer.isRecognitionAvailable(context)
        } catch (_: Exception) { false }
    }

    /** Human readable (Hebrew) reason when [isAvailable] is false, or null. */
    fun unavailableReason(context: Context): String? = when {
        Build.VERSION.SDK_INT < 33 -> "תמלול אוטומטי דורש אנדרואיד 13 ומעלה"
        !isAvailable(context) -> "לא נמצא שירות זיהוי דיבור במכשיר. התקן/עדכן את אפליקציית Google או את \"שירותי הדיבור של Google\""
        else -> null
    }

    suspend fun transcribe(
        context: Context,
        clip: Clip,
        languageTag: String = "he-IL",
        onProgress: (Float) -> Unit = {},
        onStatus: (String) -> Unit = {},
    ): List<Caption> {
        try {
            unavailableReason(context)?.let { onStatus(it); return emptyList() }
            if (clip.type == "image") { onStatus("לתמונה אין שמע לתמלול"); return emptyList() }
            val app = context.applicationContext

            // ---- choose recognizer
            onStatus("בודק זיהוי דיבור במכשיר…")
            var onDevice = SpeechRecognizer.isOnDeviceRecognitionAvailable(app)
            if (onDevice) {
                when (checkLanguage(app, languageTag)) {
                    LangState.INSTALLED, LangState.UNKNOWN -> {}
                    LangState.DOWNLOADING -> {
                        onStatus("חבילת השפה עדיין יורדת למכשיר — מנסה דרך שירות הזיהוי הרגיל")
                        onDevice = false
                    }
                    LangState.NOT_INSTALLED -> {
                        requestDownload(app, languageTag)
                        onStatus("חבילת הזיהוי לשפה לא מותקנת במכשיר — התחלתי להוריד אותה. בינתיים מנסה דרך שירות הזיהוי הרגיל")
                        onDevice = false
                    }
                    LangState.UNSUPPORTED -> onDevice = false
                }
                if (!onDevice && !SpeechRecognizer.isRecognitionAvailable(app)) {
                    onStatus("חבילת השפה לזיהוי דיבור לא מותקנת. התקן אותה בהגדרות > מערכת > שפות > זיהוי דיבור במכשיר, ונסה שוב")
                    return emptyList()
                }
            }

            // ---- decode audio
            onStatus("מפענח את השמע…")
            val pcm = withContext(Dispatchers.IO) {
                PcmDecoder.decodeMono16(app, Uri.parse(clip.uri), clip.startMs, clip.endMs, RATE) { onProgress(it * 0.15f) }
            }
            if (pcm == null || pcm.size < RATE / 4) { onStatus("לקליפ אין ערוץ שמע"); return emptyList() }

            val chunks = withContext(Dispatchers.Default) { splitUtterances(pcm) }
            if (chunks.isEmpty()) { onStatus("לא נמצא דיבור בקליפ"); onProgress(1f); return emptyList() }

            // ---- recognise chunk by chunk
            val out = ArrayList<Caption>()
            val session = RecognizerSession(app, onDevice)
            try {
                var failures = 0
                for ((i, ch) in chunks.withIndex()) {
                    onStatus("מתמלל… ${i + 1}/${chunks.size}")
                    var res = session.recognize(pcm, ch.first, ch.second, languageTag)
                    if (res.error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || res.error == SpeechRecognizer.ERROR_CLIENT) {
                        session.reset(); delay(400)
                        res = session.recognize(pcm, ch.first, ch.second, languageTag)
                    }
                    if (res.fatal != null) {
                        // on-device failed hard: try once with the default service
                        if (session.onDevice && SpeechRecognizer.isRecognitionAvailable(app) && out.isEmpty()) {
                            session.switchToDefault()
                            res = session.recognize(pcm, ch.first, ch.second, languageTag)
                        }
                        if (res.fatal != null) { onStatus(res.fatal); break }
                    }
                    if (res.error != null && res.text.isNullOrBlank()) failures++
                    res.text?.takeIf { it.isNotBlank() }?.let { text ->
                        out += pieces(text, clip.startMs + ch.first * 1000L / RATE, clip.startMs + ch.second * 1000L / RATE)
                    }
                    onProgress(0.15f + 0.85f * (i + 1) / chunks.size)
                }
                if (out.isEmpty() && failures == chunks.size) onStatus("זיהוי הדיבור לא החזיר טקסט. ודא שחבילת השפה מותקנת ונסה שוב")
                else if (out.isNotEmpty()) onStatus("נוצרו ${out.size} כתוביות")
            } finally {
                session.destroy()
            }
            onProgress(1f)
            return out.map { c -> Caption(c.startMs.coerceIn(clip.startMs, clip.endMs), c.endMs.coerceIn(clip.startMs, clip.endMs), c.text) }
                .filter { it.endMs > it.startMs }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onStatus("שגיאה בתמלול: ${e.message ?: e.javaClass.simpleName}")
            return emptyList()
        }
    }

    // ------------------------------------------------------------------ utterance splitting

    /** Returns [startSample, endSample) ranges of speech, each <= ~5 s. */
    internal fun splitUtterances(pcm: ShortArray): List<Pair<Int, Int>> {
        val frame = RATE / 50 // 20 ms
        val nf = pcm.size / frame
        if (nf == 0) return emptyList()
        val rms = FloatArray(nf)
        for (f in 0 until nf) {
            var acc = 0.0
            val o = f * frame
            for (i in o until o + frame) { val v = pcm[i] / 32768.0; acc += v * v }
            rms[f] = sqrt(acc / frame).toFloat()
        }
        val sorted = rms.sorted()
        val floor = sorted[(nf * 0.1).toInt().coerceIn(0, nf - 1)]
        val loud = sorted[(nf * 0.95).toInt().coerceIn(0, nf - 1)]
        val thr = max(max(floor * 2.5f, 0.006f), loud * 0.08f).coerceAtMost(loud * 0.6f + 1e-4f)
        val speech = BooleanArray(nf) { rms[it] > thr }
        // close short gaps (<= 300 ms) and drop blips (< 100 ms)
        fillGaps(speech, 15, true); fillGaps(speech, 5, false)
        val segs = ArrayList<Pair<Int, Int>>()
        var i = 0
        while (i < nf) {
            if (!speech[i]) { i++; continue }
            var j = i
            while (j < nf && speech[j]) j++
            segs += i to j
            i = j
        }
        // split long segments at the quietest frame between 2.5 s and 5 s
        val maxF = 250; val minF = 125
        val split = ArrayList<Pair<Int, Int>>()
        for ((a0, b) in segs) {
            var a = a0
            while (b - a > maxF) {
                var cut = a + maxF; var best = Float.MAX_VALUE
                for (k in a + minF until min(b, a + maxF)) {
                    // prefer low energy, smoothed over 3 frames
                    val e = rms[k] + (if (k > 0) rms[k - 1] else 0f) + (if (k + 1 < nf) rms[k + 1] else 0f)
                    if (e < best) { best = e; cut = k }
                }
                split += a to cut
                a = cut
            }
            split += a to b
        }
        val pad = 8 // 160 ms
        return split.filter { it.second - it.first >= 10 }
            .map { (a, b) -> (max(0, a - pad) * frame) to (min(nf, b + pad) * frame) }
    }

    private fun fillGaps(v: BooleanArray, maxLen: Int, value: Boolean) {
        var i = 0
        while (i < v.size) {
            if (v[i] == value) { i++; continue }
            var j = i
            while (j < v.size && v[j] != value) j++
            if (j - i <= maxLen && i > 0 && j < v.size) for (k in i until j) v[k] = value
            i = j
        }
    }

    /** Splits [text] spoken between [startMs]..[endMs] into <= 6 word pieces with proportional timing. */
    fun pieces(text: String, startMs: Long, endMs: Long, maxWords: Int = 6): List<Caption> {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        // choose group size so pieces are balanced (e.g. 7 words -> 4+3, not 6+1)
        val groups = (words.size + maxWords - 1) / maxWords
        val per = (words.size + groups - 1) / groups
        val chunks = words.chunked(per)
        val weights = chunks.map { c -> c.sumOf { it.length + 1 }.toDouble() }
        val total = weights.sum()
        val span = (endMs - startMs).coerceAtLeast(1)
        var acc = 0.0
        return chunks.mapIndexed { i, c ->
            val a = startMs + (span * acc / total).toLong()
            acc += weights[i]
            val b = startMs + (span * acc / total).toLong()
            Caption(a, b, c.joinToString(" "))
        }
    }

    // ------------------------------------------------------------------ language pack

    private enum class LangState { INSTALLED, DOWNLOADING, NOT_INSTALLED, UNSUPPORTED, UNKNOWN }

    private fun norm(tag: String): String = tag.lowercase().replace('_', '-').substringBefore('-').let { if (it == "iw") "he" else it }

    private fun recognizerIntent(lang: String): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
    }

    private suspend fun checkLanguage(context: Context, lang: String): LangState {
        if (Build.VERSION.SDK_INT < 33) return LangState.UNKNOWN
        return withContext(Dispatchers.Main) {
            withTimeoutOrNull(5000) {
                suspendCancellableCoroutine { cont ->
                    val sr = try { SpeechRecognizer.createOnDeviceSpeechRecognizer(context) } catch (_: Exception) { null }
                    if (sr == null) { cont.resume(LangState.UNKNOWN); return@suspendCancellableCoroutine }
                    cont.invokeOnCancellation { try { sr.destroy() } catch (_: Exception) {} }
                    try {
                        sr.checkRecognitionSupport(recognizerIntent(lang), context.mainExecutor, object : RecognitionSupportCallback {
                            override fun onSupportResult(support: RecognitionSupport) {
                                val l = norm(lang)
                                val st = when {
                                    support.installedOnDeviceLanguages.any { norm(it) == l } -> LangState.INSTALLED
                                    support.pendingOnDeviceLanguages.any { norm(it) == l } -> LangState.DOWNLOADING
                                    support.supportedOnDeviceLanguages.any { norm(it) == l } -> LangState.NOT_INSTALLED
                                    else -> LangState.UNSUPPORTED
                                }
                                try { sr.destroy() } catch (_: Exception) {}
                                if (cont.isActive) cont.resume(st)
                            }
                            override fun onError(error: Int) {
                                try { sr.destroy() } catch (_: Exception) {}
                                if (cont.isActive) cont.resume(LangState.UNKNOWN)
                            }
                        })
                    } catch (_: Exception) {
                        try { sr.destroy() } catch (_: Exception) {}
                        if (cont.isActive) cont.resume(LangState.UNKNOWN)
                    }
                }
            } ?: LangState.UNKNOWN
        }
    }

    private suspend fun requestDownload(context: Context, lang: String) {
        if (Build.VERSION.SDK_INT < 33) return
        withContext(Dispatchers.Main) {
            try {
                val sr = SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
                sr.triggerModelDownload(recognizerIntent(lang))
                delay(300)
                sr.destroy()
            } catch (_: Exception) {}
        }
    }

    // ------------------------------------------------------------------ recognition session

    private class ChunkResult(val text: String?, val error: Int?, val fatal: String?)

    private class RecognizerSession(val context: Context, var onDevice: Boolean) {
        private var sr: SpeechRecognizer? = null

        private fun ensure(): SpeechRecognizer {
            sr?.let { return it }
            val r = if (onDevice && Build.VERSION.SDK_INT >= 31) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
            else SpeechRecognizer.createSpeechRecognizer(context)
            sr = r
            return r
        }

        suspend fun reset() = withContext(Dispatchers.Main) { try { sr?.destroy() } catch (_: Exception) {}; sr = null }
        suspend fun switchToDefault() { reset(); onDevice = false }
        suspend fun destroy() = reset()

        suspend fun recognize(pcm: ShortArray, from: Int, to: Int, lang: String): ChunkResult {
            val durMs = (to - from) * 1000L / RATE
            return withContext(Dispatchers.Main) {
                withTimeoutOrNull(20_000 + durMs * 3) {
                    suspendCancellableCoroutine { cont ->
                        val pipe = try { ParcelFileDescriptor.createPipe() } catch (e: IOException) {
                            cont.resume(ChunkResult(null, null, "שגיאה פנימית (pipe)")); return@suspendCancellableCoroutine
                        }
                        val read = pipe[0]; val write = pipe[1]
                        var finished = false
                        fun finish(r: ChunkResult) {
                            if (finished) return
                            finished = true
                            try { read.close() } catch (_: Exception) {}
                            if (cont.isActive) cont.resume(r)
                        }
                        val recognizer = try { ensure() } catch (e: Exception) {
                            try { read.close(); write.close() } catch (_: Exception) {}
                            cont.resume(ChunkResult(null, null, "לא ניתן להפעיל את זיהוי הדיבור")); return@suspendCancellableCoroutine
                        }
                        recognizer.setRecognitionListener(object : RecognitionListener {
                            override fun onReadyForSpeech(params: Bundle?) {}
                            override fun onBeginningOfSpeech() {}
                            override fun onRmsChanged(rmsdB: Float) {}
                            override fun onBufferReceived(buffer: ByteArray?) {}
                            override fun onEndOfSpeech() {}
                            override fun onPartialResults(partialResults: Bundle?) {}
                            override fun onEvent(eventType: Int, params: Bundle?) {}
                            override fun onResults(results: Bundle?) {
                                val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                                finish(ChunkResult(list?.firstOrNull(), null, null))
                            }
                            override fun onError(error: Int) {
                                finish(ChunkResult(null, error, fatalMessage(error)))
                            }
                        })
                        cont.invokeOnCancellation {
                            try { recognizer.cancel() } catch (_: Exception) {}
                            try { read.close() } catch (_: Exception) {}
                        }
                        val intent = recognizerIntent(lang).apply {
                            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false)
                            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, onDevice)
                            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
                            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, RATE)
                            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 600L)
                        }
                        try {
                            recognizer.startListening(intent)
                        } catch (e: Exception) {
                            try { write.close() } catch (_: Exception) {}
                            finish(ChunkResult(null, SpeechRecognizer.ERROR_CLIENT, null)); return@suspendCancellableCoroutine
                        }
                        // stream the PCM (+ 0.6 s of silence so the endpointer fires) on a worker thread
                        Thread({
                            try {
                                ParcelFileDescriptor.AutoCloseOutputStream(write).use { os ->
                                    val bb = ByteBuffer.allocate(4096).order(ByteOrder.LITTLE_ENDIAN)
                                    var i = from
                                    val end = to + RATE * 6 / 10
                                    while (i < end) {
                                        bb.clear()
                                        while (bb.remaining() >= 2 && i < end) { bb.putShort(if (i < to) pcm[i] else 0); i++ }
                                        os.write(bb.array(), 0, bb.position())
                                    }
                                    os.flush()
                                }
                            } catch (_: Exception) { /* reader closed early: fine */ }
                        }, "captioner-pipe").start()
                    }
                } ?: run {
                    try { sr?.cancel() } catch (_: Exception) {}
                    ChunkResult(null, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, null)
                }
            }
        }

        private fun fatalMessage(error: Int): String? = when (error) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> null
            SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> null
            SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED ->
                "השפה אינה נתמכת על ידי שירות זיהוי הדיבור במכשיר"
            SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE ->
                "חבילת השפה לזיהוי דיבור לא זמינה. התקן אותה בהגדרות > מערכת > שפות > זיהוי דיבור במכשיר ונסה שוב"
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "חסרה הרשאת מיקרופון לזיהוי דיבור"
            SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                "אין חיבור לרשת עבור שירות זיהוי הדיבור"
            SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_SERVER_DISCONNECTED ->
                "שירות זיהוי הדיבור התנתק. נסה שוב"
            SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "יותר מדי בקשות לשירות זיהוי הדיבור. נסה שוב מאוחר יותר"
            SpeechRecognizer.ERROR_AUDIO -> "שירות זיהוי הדיבור לא הצליח לקרוא את השמע (ייתכן שאינו תומך בתמלול קבצים)"
            else -> null
        }
    }
}
