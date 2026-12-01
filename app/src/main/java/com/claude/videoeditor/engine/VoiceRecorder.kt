package com.claude.videoeditor.engine

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.os.SystemClock
import java.io.File
import kotlin.math.log10
import kotlin.math.max

/**
 * CONTRACT (engine owner implements): records a voiceover from the microphone to an audio file (m4a/AAC).
 * Caller (UI) is responsible for requesting RECORD_AUDIO permission before start().
 *
 * Files are written to `filesDir/voiceovers/vo_<timestamp>.m4a` (AAC-LC, 48 kHz mono, 128 kbps).
 */
class VoiceRecorder(private val context: Context) {
    var isRecording: Boolean = false
        private set

    private var recorder: MediaRecorder? = null
    private var file: File? = null
    private var startedAt = 0L
    private var smoothed = 0f

    /** Elapsed recording time in ms (0 when idle). */
    val elapsedMs: Long get() = if (isRecording) SystemClock.elapsedRealtime() - startedAt else 0L

    /** Starts recording. Returns false on failure. */
    fun start(): Boolean {
        if (isRecording) return true
        val dir = File(context.filesDir, "voiceovers").apply { mkdirs() }
        val f = File(dir, "vo_${System.currentTimeMillis()}.m4a")
        val r = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()
        return try {
            // VOICE_RECOGNITION is tuned for clean speech (no AGC pumping); fall back to MIC.
            try { r.setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION) } catch (_: Exception) { r.setAudioSource(MediaRecorder.AudioSource.MIC) }
            r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioChannels(1)
            r.setAudioSamplingRate(48_000)
            r.setAudioEncodingBitRate(128_000)
            r.setOutputFile(f.absolutePath)
            r.prepare()
            r.start()
            recorder = r; file = f
            startedAt = SystemClock.elapsedRealtime()
            smoothed = 0f
            isRecording = true
            true
        } catch (e: Exception) {
            try { r.release() } catch (_: Exception) {}
            f.delete()
            false
        }
    }

    /** Stops and returns the recorded file (in app storage, persistent), or null. */
    fun stop(): File? {
        val r = recorder ?: return null
        val f = file
        val tooShort = SystemClock.elapsedRealtime() - startedAt < 300
        var ok = true
        try { r.stop() } catch (_: Exception) { ok = false } // stop() throws if nothing was recorded
        try { r.release() } catch (_: Exception) {}
        recorder = null; file = null; isRecording = false
        if (!ok || tooShort || f == null || !f.exists() || f.length() < 512) { f?.delete(); return null }
        return f
    }

    /** Stops and deletes the current recording. */
    fun cancel() { stop()?.delete() }

    /** Current input level 0..1 for a live meter (log-scaled, smoothed). Call ~10-30x per second. */
    fun level(): Float {
        val r = recorder ?: return 0f
        val amp = try { r.maxAmplitude } catch (_: Exception) { 0 }
        // map -50 dBFS..0 dBFS to 0..1
        val db = 20f * log10(max(amp, 1) / 32767f)
        val v = ((db + 50f) / 50f).coerceIn(0f, 1f)
        smoothed = if (v > smoothed) v else smoothed * 0.8f + v * 0.2f
        return smoothed
    }
}
