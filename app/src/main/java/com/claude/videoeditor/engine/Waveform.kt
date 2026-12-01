package com.claude.videoeditor.engine

import android.content.Context

/**
 * CONTRACT (engine owner implements): audio peaks for drawing waveforms in the timeline.
 * Returns [buckets] values 0..1 covering source range [startMs, endMs). Empty array if no audio. Call off main thread.
 * Implementation should cache results per (uri,start,end,buckets).
 */
object Waveform {
    fun peaks(context: Context, uri: String, startMs: Long, endMs: Long, buckets: Int): FloatArray = FloatArray(0)
}
