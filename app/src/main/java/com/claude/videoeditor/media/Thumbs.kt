package com.claude.videoeditor.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import com.claude.videoeditor.engine.Waveform
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * Off-main-thread frame/image/waveform loading with in-memory LRU caches.
 * Video frames are corrected for container rotation (portrait phone videos).
 */
object Thumbs {
    private val frameDispatcher = Executors.newFixedThreadPool(2).asCoroutineDispatcher()
    private val waveDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()

    private val maxKb = (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt().coerceIn(8 * 1024, 96 * 1024)
    private val cache = object : LruCache<String, Bitmap>(maxKb) {
        override fun sizeOf(key: String, value: Bitmap) = (value.byteCount / 1024).coerceAtLeast(1)
    }
    private val waves = LruCache<String, FloatArray>(200)

    private class Src(val r: MediaMetadataRetriever, val rawW: Int, val rawH: Int, val rotation: Int)

    private val sources = object : LinkedHashMap<String, Src>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Src>?): Boolean {
            if (size > 6) {
                eldest?.value?.let { s -> synchronized(s) { try { s.r.release() } catch (_: Exception) {} } }
                return true
            }
            return false
        }
    }

    private fun source(context: Context, uri: String): Src? {
        synchronized(sources) { sources[uri]?.let { return it } }
        return try {
            val r = MediaMetadataRetriever()
            r.setDataSource(context, Uri.parse(uri))
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val s = Src(r, w, h, rot)
            synchronized(sources) { sources[uri] = s }
            s
        } catch (e: Exception) {
            null
        }
    }

    fun key(uri: String, timeMs: Long, maxSide: Int) = "$uri@$timeMs#$maxSide"
    fun cached(uri: String, timeMs: Long, maxSide: Int): Bitmap? = cache.get(key(uri, timeMs, maxSide))

    /** Video frame at [timeMs] (source time), or the image itself for image clips. */
    suspend fun frame(context: Context, uri: String, type: String, timeMs: Long, maxSide: Int = 160): Bitmap? {
        val t = if (type == "image") 0L else timeMs
        val k = key(uri, t, maxSide)
        cache.get(k)?.let { return it }
        return withContext(frameDispatcher) {
            cache.get(k)?.let { return@withContext it }
            val bmp = if (type == "image") decodeImage(context, uri, maxSide) else videoFrame(context, uri, t, maxSide)
            if (bmp != null) cache.put(k, bmp)
            bmp
        }
    }

    /** Blocking variant for background work (e.g. sending frames to Claude). */
    fun frameBlocking(context: Context, uri: String, type: String, timeMs: Long, maxSide: Int): Bitmap? =
        if (type == "image") decodeImage(context, uri, maxSide) else videoFrame(context, uri, timeMs, maxSide)

    private fun videoFrame(context: Context, uri: String, timeMs: Long, maxSide: Int): Bitmap? {
        val s = source(context, uri) ?: return null
        return synchronized(s) {
            try {
                val rw = if (s.rawW > 0) s.rawW else 16
                val rh = if (s.rawH > 0) s.rawH else 9
                val scale = maxSide.toFloat() / max(rw, rh)
                var bmp = s.r.getScaledFrameAtTime(
                    timeMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    (rw * scale).toInt().coerceAtLeast(2), (rh * scale).toInt().coerceAtLeast(2)
                ) ?: return@synchronized null
                // Some devices return frames without applying container rotation: fix if orientation doesn't match.
                if ((s.rotation == 90 || s.rotation == 270) && rw != rh) {
                    val bmpLandscape = bmp.width > bmp.height
                    val rawLandscape = rw > rh
                    if (bmpLandscape == rawLandscape) {
                        val m = Matrix().apply { postRotate(s.rotation.toFloat()) }
                        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                        if (rotated != bmp) bmp.recycle()
                        bmp = rotated
                    }
                } else if (s.rotation == 180) {
                    // frames are normally already upright; nothing to do
                }
                bmp
            } catch (e: Exception) {
                null
            }
        }
    }

    fun decodeImage(context: Context, uri: String, maxSide: Int): Bitmap? = try {
        val src = ImageDecoder.createSource(context.contentResolver, Uri.parse(uri))
        ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            val w = info.size.width; val h = info.size.height
            val scale = (maxSide.toFloat() / max(w, h)).coerceAtMost(1f)
            decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
    } catch (e: Exception) {
        null
    }

    /** Image size after EXIF orientation (ImageDecoder applies it). */
    fun imageSize(context: Context, uri: String): Pair<Int, Int>? = try {
        var out: Pair<Int, Int>? = null
        val src = ImageDecoder.createSource(context.contentResolver, Uri.parse(uri))
        ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
            out = info.size.width to info.size.height
            decoder.setTargetSize(2, 2)
        }
        out
    } catch (e: Exception) {
        null
    }

    suspend fun peaks(context: Context, uri: String, startMs: Long, endMs: Long, buckets: Int): FloatArray {
        val k = "$uri|$startMs|$endMs|$buckets"
        waves.get(k)?.let { return it }
        return withContext(waveDispatcher) {
            waves.get(k)?.let { return@withContext it }
            val v = try { Waveform.peaks(context, uri, startMs, endMs, buckets) } catch (e: Exception) { FloatArray(0) }
            waves.put(k, v)
            v
        }
    }
}
