@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.claude.videoeditor.engine

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.effect.OverlayEffect
import androidx.media3.effect.Presentation
import androidx.media3.effect.SpeedChangeEffect
import androidx.media3.effect.TextureOverlay
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import com.claude.videoeditor.model.Project
import com.google.common.collect.ImmutableList
import java.io.File

class Exporter(private val context: Context) {

    private var transformer: Transformer? = null
    private val handler = Handler(Looper.getMainLooper())

    private fun volumeProcessor(volume: Float): AudioProcessor = ChannelMixingAudioProcessor().apply {
        putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(1, 2).scaleBy(volume))
        putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(2, 2).scaleBy(volume))
    }

    fun buildComposition(project: Project): Composition {
        val (w, h) = project.outputSize()
        val layout = if (project.fill) Presentation.LAYOUT_SCALE_TO_FIT_WITH_CROP else Presentation.LAYOUT_SCALE_TO_FIT

        val items = project.clips.map { clip ->
            val mediaItem = MediaItem.Builder()
                .setUri(Uri.parse(clip.uri))
                .setClippingConfiguration(
                    MediaItem.ClippingConfiguration.Builder()
                        .setStartPositionMs(clip.startMs)
                        .setEndPositionMs(clip.endMs)
                        .build()
                ).build()

            val video = mutableListOf<Effect>()
            if (clip.speed != 1f) video += SpeedChangeEffect(clip.speed)
            video += VideoEffects.colorEffects(clip)
            video += Presentation.createForWidthAndHeight(w, h, layout)

            val audio = mutableListOf<AudioProcessor>()
            if (clip.speed != 1f) audio += SonicAudioProcessor().apply { setSpeed(clip.speed); setPitch(1f) }
            audio += volumeProcessor(clip.volume)

            EditedMediaItem.Builder(mediaItem)
                .setEffects(Effects(audio, video))
                .build()
        }

        val sequences = mutableListOf(EditedMediaItemSequence.withAudioAndVideoFrom(items))

        project.music?.let { m ->
            val music = EditedMediaItem.Builder(MediaItem.fromUri(Uri.parse(m.uri)))
                .setRemoveVideo(true)
                .setEffects(Effects(listOf(volumeProcessor(m.volume)), listOf()))
                .build()
            sequences += EditedMediaItemSequence.Builder(setOf(androidx.media3.common.C.TRACK_TYPE_AUDIO)).addItem(music).setIsLooping(true).build()
        }

        val globalVideo = mutableListOf<Effect>()
        if (project.texts.isNotEmpty()) {
            val overlays = ImmutableList.builder<TextureOverlay>()
            project.texts.forEach { overlays.add(VideoEffects.textOverlay(it, h)) }
            globalVideo += OverlayEffect(overlays.build())
        }
        if (project.fadeInOut) globalVideo += VideoEffects.fade(project.totalMs * 1000)

        return Composition.Builder(sequences)
            .setEffects(Effects(listOf(), globalVideo))
            .build()
    }

    /**
     * Exports on the main thread. [onProgress] 0..100, [onDone] gets gallery Uri or error message.
     */
    fun export(
        project: Project,
        onProgress: (Int) -> Unit,
        onDone: (Uri?, String?) -> Unit,
    ) {
        handler.post {
            val out = File(context.cacheDir, "export_${System.currentTimeMillis()}.mp4")
            val composition = try {
                buildComposition(project)
            } catch (e: Exception) {
                onDone(null, e.message ?: e.toString()); return@post
            }
            val t = Transformer.Builder(context)
                .setVideoMimeType(MimeTypes.VIDEO_H264)
                .setAudioMimeType(MimeTypes.AUDIO_AAC)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        transformer = null
                        val uri = try { saveToGallery(out) } catch (e: Exception) { null }
                        out.delete()
                        if (uri != null) onDone(uri, null) else onDone(null, "שמירה לגלריה נכשלה")
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        transformer = null
                        out.delete()
                        onDone(null, exportException.message ?: exportException.errorCodeName)
                    }
                })
                .build()
            transformer = t
            t.start(composition, out.absolutePath)
            val holder = ProgressHolder()
            val poll = object : Runnable {
                override fun run() {
                    val tr = transformer ?: return
                    if (tr.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
                    handler.postDelayed(this, 300)
                }
            }
            handler.post(poll)
        }
    }

    fun cancel() {
        handler.post { transformer?.cancel(); transformer = null }
    }

    private fun saveToGallery(file: File): Uri? {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "Claude_${System.currentTimeMillis()}.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/ClaudeEditor")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        resolver.openOutputStream(uri)?.use { os -> file.inputStream().use { it.copyTo(os) } }
        values.clear()
        values.put(MediaStore.Video.Media.IS_PENDING, 0)
        resolver.update(uri, values, null, null)
        return uri
    }
}
