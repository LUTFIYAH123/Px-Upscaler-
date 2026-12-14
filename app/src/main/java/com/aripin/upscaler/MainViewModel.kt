package com.aripin.upscaler

import android.app.Application
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class UiState(
    val uri: Uri? = null,
    val source: Source? = null,
    val preview: Bitmap? = null,
    val target: Target? = null,
    val useAi: Boolean = true,
    val sharpness: Float = 0.7f,
    val busy: Boolean = false,
    val progress: Float = 0f,
    val result: Uri? = null,
    val before: Bitmap? = null,
    val after: Bitmap? = null,
    val message: String? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    var state by mutableStateOf(UiState())
        private set
    private var job: Job? = null

    fun setTarget(t: Target) { state = state.copy(target = t) }
    fun setAi(v: Boolean) { state = state.copy(useAi = v) }
    fun setSharpness(v: Float) { state = state.copy(sharpness = v) }
    fun cancel() { job?.cancel() }

    fun load(uri: Uri) {
        val context = getApplication<Application>()
        job?.cancel()
        state = UiState(useAi = state.useAi, sharpness = state.sharpness)
        job = viewModelScope.launch {
            try {
                val isVideo = context.contentResolver.getType(uri)?.startsWith("video") == true
                val (source, preview) = withContext(Dispatchers.IO) {
                    if (isVideo) readVideo(uri) else {
                        val bmp = ImageUpscaler.decode(context, uri)
                        Source(bmp.width, bmp.height, false) to thumbnail(bmp)
                    }
                }
                val first = Target.optionsFor(source).firstOrNull { it.blockedReason(source) == null }
                state = state.copy(uri = uri, source = source, preview = preview, target = first)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                state = state.copy(message = "Gagal membuka file: ${e.message}")
            }
        }
    }

    fun start() {
        val s = state
        val uri = s.uri ?: return
        val source = s.source ?: return
        val target = s.target ?: return
        val context = getApplication<Application>()
        val (w, h) = target.size(source)
        state = s.copy(busy = true, progress = 0f, message = null, result = null, before = null, after = null)

        job = viewModelScope.launch {
            val temp = File(context.cacheDir, "upscale.mp4")
            val progress: (Float) -> Unit = { p ->
                viewModelScope.launch { state = state.copy(progress = p) }
            }
            try {
                if (source.isVideo) {
                    temp.delete()
                    val scale = w.toFloat() / source.width
                    val r = VideoUpscaler.run(context, uri, w, h, scale, s.sharpness, temp, progress)
                    val saved = withContext(Dispatchers.IO) { MediaSaver.video(context, temp) }
                    // Encoder HP bisa menurunkan resolusi; tampilkan ukuran yang benar-benar jadi.
                    val (before, after) = withContext(Dispatchers.IO) { frame(uri) to frame(saved) }
                    state = state.copy(result = saved, before = before, after = after, message = "Tersimpan di Movies/Upscaler (${r.width}×${r.height})")
                } else {
                    val (saved, before, after) = withContext(Dispatchers.Default) {
                        val src = ImageUpscaler.decode(context, uri)
                        val out = if (s.useAi) ImageUpscaler.ai(context, src, w, h, progress)
                        else ImageUpscaler.fast(src, w, h, progress)
                        Triple(MediaSaver.image(context, out), src, out)
                    }
                    state = state.copy(result = saved, before = before, after = after, message = "Tersimpan di Pictures/Upscaler ($w×$h)")
                }
            } catch (e: CancellationException) {
                state = state.copy(message = "Dibatalkan")
                throw e
            } catch (e: OutOfMemoryError) {
                state = state.copy(message = "Memori tidak cukup. Pilih resolusi lebih kecil.")
            } catch (e: Throwable) {
                state = state.copy(message = "Gagal: ${e.message}")
            } finally {
                temp.delete()
                state = state.copy(busy = false)
            }
        }
    }

    /** Frame di detik ke-1 (atau awal) untuk perbandingan sebelum/sesudah. */
    private fun frame(uri: Uri): Bitmap? = runCatching {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(getApplication<Application>(), uri)
            r.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST)
        } finally {
            r.release()
        }
    }.getOrNull()

    private fun thumbnail(b: Bitmap): Bitmap {
        val scale = 1080f / maxOf(b.width, b.height)
        return if (scale >= 1f) b
        else Bitmap.createScaledBitmap(b, (b.width * scale).toInt().coerceAtLeast(1), (b.height * scale).toInt().coerceAtLeast(1), true)
    }

    private fun readVideo(uri: Uri): Pair<Source, Bitmap?> {
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(getApplication<Application>(), uri)
            fun int(key: Int) = r.extractMetadata(key)?.toIntOrNull() ?: 0
            var w = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            var h = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            require(w > 0 && h > 0) { "ukuran video tidak terbaca" }
            if (int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0) w = h.also { h = w }
            return Source(w, h, true) to r.frameAtTime?.let { thumbnail(it) }
        } finally {
            r.release()
        }
    }
}
