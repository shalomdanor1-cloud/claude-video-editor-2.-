package com.claude.videoeditor.engine

import android.content.Context
import java.io.File

/**
 * CONTRACT (engine owner implements): records a voiceover from the microphone to an audio file (m4a/AAC).
 * Caller (UI) is responsible for requesting RECORD_AUDIO permission before start().
 */
class VoiceRecorder(private val context: Context) {
    var isRecording: Boolean = false
        private set

    /** Starts recording. Returns false on failure. */
    fun start(): Boolean = false

    /** Stops and returns the recorded file (in app storage, persistent), or null. */
    fun stop(): File? = null

    /** Current input level 0..1 for a live meter. */
    fun level(): Float = 0f
}
