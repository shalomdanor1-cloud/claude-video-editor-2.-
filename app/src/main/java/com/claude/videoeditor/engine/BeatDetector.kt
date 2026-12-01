package com.claude.videoeditor.engine

import android.content.Context

/**
 * CONTRACT (engine owner implements): beat timestamps (ms, source time of the audio file) for beat-synced cutting.
 * Call off main thread. Empty list on failure.
 */
object BeatDetector {
    fun beats(context: Context, uri: String, onProgress: (Float) -> Unit = {}): List<Long> = emptyList()
}
