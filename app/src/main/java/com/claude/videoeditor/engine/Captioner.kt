package com.claude.videoeditor.engine

import android.content.Context
import com.claude.videoeditor.model.Caption
import com.claude.videoeditor.model.Clip

/**
 * CONTRACT (engine owner implements): speech-to-text for a clip's audio, on device where possible.
 * Returns caption segments in SOURCE time of the clip (within clip.startMs..clip.endMs), ideally short (<= ~6 words / 2.5s each).
 * Must be safe to call from a background coroutine. Never throws; returns empty list on failure and reports via [onStatus].
 */
object Captioner {
    fun isAvailable(context: Context): Boolean = false

    suspend fun transcribe(
        context: Context,
        clip: Clip,
        languageTag: String = "he-IL",
        onProgress: (Float) -> Unit = {},
        onStatus: (String) -> Unit = {},
    ): List<Caption> = emptyList()
}
