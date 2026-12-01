@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.claude.videoeditor.player

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SilenceMediaSource
import com.claude.videoeditor.engine.VideoEffects
import com.claude.videoeditor.model.AudioItem
import com.claude.videoeditor.model.Clip
import com.claude.videoeditor.model.Overlay
import com.claude.videoeditor.model.Project
import kotlin.math.abs

/**
 * Preview playback of the whole project:
 *  - main player: one media source per clip (video clipped to trim range; images are a silent
 *    placeholder of the same duration and are drawn by Compose on top),
 *  - one extra player per audio track (music / voiceover / sfx), kept in sync with the timeline,
 *  - one extra player per video overlay (PiP), rendered by the UI into its own TextureView.
 * All methods must be called on the main thread.
 */
class PreviewPlayer(private val context: Context) {

    val main: ExoPlayer = ExoPlayer.Builder(context).build()
    private val sourceFactory = DefaultMediaSourceFactory(context)

    /** Current position on the output timeline (ms). */
    var timeMs by mutableLongStateOf(0L)
        private set
    var playing by mutableStateOf(false)
        private set
    var videoWidth by mutableIntStateOf(0)
        private set
    var videoHeight by mutableIntStateOf(0)
        private set
    var error by mutableStateOf<String?>(null)
    /** Current clip index on the timeline. */
    var clipIndex by mutableIntStateOf(0)
        private set
    /** Mutes all preview audio (e.g. while recording a voiceover). */
    var muted = false

    val overlayPlayers = mutableStateMapOf<String, ExoPlayer>()
    private val audioPlayers = HashMap<String, ExoPlayer>()

    private var project = Project()
    private var segmentKey: List<String> = emptyList()
    private var effectsKey: Clip? = null
    private var scrubbing = false
    private var lastScrubSeek = 0L
    private var errorCount = 0

    /** True if the engine's previewEffects already renders crop/rotate/flip (so the UI must not do it again). */
    val engineGeometry: Boolean = try {
        val base = Clip(uri = "x", name = "x", sourceDurationMs = 1000)
        VideoEffects.previewEffects(base.copy(rotation = 90, flipH = true, cropL = 0.1f, cropR = 0.1f)).size >
            VideoEffects.previewEffects(base).size
    } catch (e: Throwable) {
        false
    }

    init {
        main.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                clipIndex = main.currentMediaItemIndex
                applyClipParams(main.currentMediaItemIndex)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    pause()
                    timeMs = project.totalMs
                }
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    videoWidth = (videoSize.width * videoSize.pixelWidthHeightRatio).toInt()
                    videoHeight = videoSize.height
                }
            }

            override fun onPlayerError(e: PlaybackException) {
                error = e.message ?: e.errorCodeName
                playing = false
                // recover: re-prepare from the current position (bounded, to avoid error loops)
                if (errorCount++ < 3) main.prepare()
            }
        })
    }

    // ------------------------------------------------------------------ project sync

    fun setProject(p: Project) {
        val old = project
        project = p
        val key = p.clips.map { "${it.id}|${it.uri}|${it.type}|${it.startMs}|${it.endMs}" }
        if (key != segmentKey) {
            segmentKey = key
            rebuild(p)
        } else {
            applyClipParams(main.currentMediaItemIndex)
            // speed changes move clips on the output timeline: keep the playhead inside the current clip
            if (!playing && old.clips.map { it.speed } != p.clips.map { it.speed }) {
                timeMs = timeMs.coerceIn(0, p.totalMs)
            }
        }
        syncAudioPlayers(p)
        syncOverlayPlayers(p)
        if (timeMs > p.totalMs) timeMs = p.totalMs
    }

    private fun mediaSource(c: Clip): MediaSource =
        if (c.type == "image") SilenceMediaSource(c.trimmedMs.coerceAtLeast(100) * 1000)
        else sourceFactory.createMediaSource(
            MediaItem.Builder().setUri(Uri.parse(c.uri)).setMediaId(c.id)
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder().setStartPositionMs(c.startMs).setEndPositionMs(c.endMs).build()
                ).build()
        )

    private fun rebuild(p: Project) {
        if (p.clips.isEmpty()) {
            main.clearMediaItems(); timeMs = 0; playing = false; main.pause()
            return
        }
        val g = timeMs.coerceIn(0, (p.totalMs - 1).coerceAtLeast(0))
        val (idx, local) = locate(p, g)
        try {
            val eff = VideoEffects.previewEffects(p.clips[idx])
            main.setVideoEffects(eff)
            effectsKey = effectsKeyOf(p.clips[idx])
        } catch (_: Throwable) {
        }
        errorCount = 0
        error = null
        main.setMediaSources(p.clips.map { mediaSource(it) }, idx, local)
        main.prepare()
        clipIndex = idx
        timeMs = g
        applyClipParams(idx)
    }

    private fun effectsKeyOf(c: Clip) = c.copy(
        id = "", name = "", startMs = 0, endMs = 0, speed = 1f, volume = 1f, transitionIn = "none", transitionMs = 0,
        audioFadeInMs = 0, audioFadeOutMs = 0, kenBurns = "none", sourceDurationMs = 0, denoise = false, reversed = false,
    )

    private fun applyClipParams(i: Int) {
        val c = project.clips.getOrNull(i) ?: return
        if (main.playbackParameters.speed != c.speed) main.setPlaybackSpeed(c.speed)
        val k = effectsKeyOf(c)
        if (k != effectsKey && c.type != "image") {
            effectsKey = k
            try {
                main.setVideoEffects(VideoEffects.previewEffects(c))
                if (!playing) main.seekTo(main.currentMediaItemIndex, main.currentPosition)
            } catch (_: Throwable) {
            }
        }
    }

    /** (clip index, position inside the clipped media item in media ms). */
    fun locate(p: Project, g: Long): Pair<Int, Long> {
        var acc = 0L
        for ((i, c) in p.clips.withIndex()) {
            if (g < acc + c.durationMs || i == p.clips.lastIndex) {
                val local = ((g - acc).coerceAtLeast(0) * c.speed).toLong().coerceIn(0, (c.trimmedMs - 1).coerceAtLeast(0))
                return i to local
            }
            acc += c.durationMs
        }
        return 0 to 0L
    }

    // ------------------------------------------------------------------ transport

    fun play() {
        if (project.clips.isEmpty()) return
        if (timeMs >= project.totalMs - 50) seekTo(0)
        playing = true
        main.play()
    }

    fun pause() {
        playing = false
        main.pause()
        audioPlayers.values.forEach { it.pause() }
        overlayPlayers.values.forEach { it.pause() }
    }

    fun toggle() = if (playing) pause() else play()

    fun beginScrub() {
        if (playing) pause()
        scrubbing = true
        main.setSeekParameters(SeekParameters.CLOSEST_SYNC)
    }

    fun endScrub() {
        scrubbing = false
        main.setSeekParameters(SeekParameters.EXACT)
        seekTo(timeMs)
    }

    fun seekTo(g: Long) {
        val p = project
        val t = g.coerceIn(0, p.totalMs)
        timeMs = t
        if (p.clips.isEmpty()) return
        if (scrubbing) {
            val now = System.currentTimeMillis()
            if (now - lastScrubSeek < 40) return
            lastScrubSeek = now
        }
        val (idx, local) = locate(p, t)
        clipIndex = idx
        main.seekTo(idx, local)
        syncAudioPlayers(p, force = true)
        syncOverlayPlayers(p, force = true)
    }

    /** Called periodically (~30 fps) from the ViewModel. */
    fun tick() {
        val p = project
        if (p.clips.isEmpty()) return
        if (playing && !scrubbing) {
            val idx = main.currentMediaItemIndex.coerceIn(0, p.clips.lastIndex)
            val c = p.clips[idx]
            clipIndex = idx
            timeMs = (p.offsetOf(idx) + (main.currentPosition / c.speed).toLong()).coerceIn(0, p.totalMs)
        }
        // per-clip volume with audio fades and global fade
        val idx = clipIndex.coerceIn(0, p.clips.lastIndex)
        val c = p.clips[idx]
        val off = p.offsetOf(idx)
        val inClip = timeMs - off
        var v = c.volume.coerceIn(0f, 1f)
        if (c.audioFadeInMs > 0 && inClip < c.audioFadeInMs) v *= (inClip.toFloat() / c.audioFadeInMs).coerceIn(0f, 1f)
        if (c.audioFadeOutMs > 0 && c.durationMs - inClip < c.audioFadeOutMs) v *= ((c.durationMs - inClip).toFloat() / c.audioFadeOutMs).coerceIn(0f, 1f)
        if (p.fadeInOut) v *= minOf(1f, timeMs / 600f, (p.totalMs - timeMs) / 600f).coerceIn(0f, 1f)
        if (c.type == "image" || !c.hasAudio || muted) v = 0f
        main.volume = v
        syncAudioPlayers(p)
        syncOverlayPlayers(p)
    }

    // ------------------------------------------------------------------ audio tracks

    fun audioRange(a: AudioItem, p: Project): LongRange {
        val len = audioLength(a)
        val end = if (a.loop) maxOf(p.totalMs, a.startMs + len) else a.startMs + len
        return a.startMs until end.coerceAtLeast(a.startMs + 1)
    }

    fun audioLength(a: AudioItem): Long {
        val srcEnd = if (a.sourceEndMs > 0) a.sourceEndMs else a.sourceDurationMs
        return (srcEnd - a.sourceStartMs).coerceAtLeast(500)
    }

    private fun syncAudioPlayers(p: Project, force: Boolean = false) {
        val ids = p.audios.map { it.id }.toSet()
        audioPlayers.keys.filter { it !in ids }.forEach { audioPlayers.remove(it)?.release() }
        val voiceActive = p.audios.any { it.kind == "voiceover" && timeMs in audioRange(it, p) }
        for (a in p.audios) {
            val ap = audioPlayers.getOrPut(a.id) {
                ExoPlayer.Builder(context).build().also {
                    it.setMediaItem(MediaItem.Builder().setUri(Uri.parse(a.uri)).setMediaId(a.uri).build())
                    it.prepare()
                }
            }
            if (ap.currentMediaItem?.mediaId != a.uri) {
                ap.setMediaItem(MediaItem.Builder().setUri(Uri.parse(a.uri)).setMediaId(a.uri).build()); ap.prepare()
            }
            val range = audioRange(a, p)
            val active = timeMs in range
            val len = audioLength(a)
            val rel = timeMs - a.startMs
            val desired = a.sourceStartMs + if (a.loop) (rel.coerceAtLeast(0) % len) else rel
            var vol = a.volume.coerceIn(0f, 1f)
            if (a.fadeInMs > 0 && rel < a.fadeInMs) vol *= (rel.toFloat() / a.fadeInMs).coerceIn(0f, 1f)
            val toEnd = range.last - timeMs
            if (a.fadeOutMs > 0 && toEnd < a.fadeOutMs) vol *= (toEnd.toFloat() / a.fadeOutMs).coerceIn(0f, 1f)
            if (p.duckMusic && a.kind == "music" && voiceActive) vol *= 0.35f
            if (p.fadeInOut) vol *= minOf(1f, timeMs / 600f, (p.totalMs - timeMs) / 600f).coerceIn(0f, 1f)
            ap.volume = if (muted) 0f else vol
            if (playing && active) {
                if (!ap.isPlaying || abs(ap.currentPosition - desired) > 300) {
                    if (abs(ap.currentPosition - desired) > 120) ap.seekTo(desired)
                    ap.play()
                }
            } else {
                if (ap.isPlaying || ap.playWhenReady) ap.pause()
                if (force && active) ap.seekTo(desired)
            }
        }
    }

    // ------------------------------------------------------------------ video overlays

    private fun syncOverlayPlayers(p: Project, force: Boolean = false) {
        val vids = p.overlays.filter { it.kind == "video" }
        val ids = vids.map { it.id }.toSet()
        overlayPlayers.keys.filter { it !in ids }.forEach { overlayPlayers.remove(it)?.release() }
        for (o in vids) {
            val op = overlayPlayers[o.id] ?: ExoPlayer.Builder(context).build().also {
                it.setMediaItem(MediaItem.Builder().setUri(Uri.parse(o.uri)).setMediaId(o.uri).build())
                it.prepare()
                overlayPlayers[o.id] = it
            }
            if (op.currentMediaItem?.mediaId != o.uri) {
                op.setMediaItem(MediaItem.Builder().setUri(Uri.parse(o.uri)).setMediaId(o.uri).build()); op.prepare()
            }
            op.volume = o.volume.coerceIn(0f, 1f)
            val active = timeMs in o.startMs until o.endMs
            val desired = o.sourceStartMs + (timeMs - o.startMs).coerceAtLeast(0)
            if (playing && active) {
                if (!op.isPlaying) { op.seekTo(desired); op.play() } else if (abs(op.currentPosition - desired) > 400) op.seekTo(desired)
            } else {
                if (op.playWhenReady) op.pause()
                if ((force || !playing) && active && abs(op.currentPosition - desired) > 60) op.seekTo(desired)
            }
        }
    }

    fun overlayActive(o: Overlay) = timeMs in o.startMs until o.endMs

    fun release() {
        main.release()
        audioPlayers.values.forEach { it.release() }; audioPlayers.clear()
        overlayPlayers.values.forEach { it.release() }; overlayPlayers.clear()
    }
}
