@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package com.aripin.upscaler

import android.content.Context
import android.media.MediaCodecList
import android.net.Uri
import android.opengl.GLES20
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.VideoFrameProcessingException
import androidx.media3.common.util.GlProgram
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.VideoEncoderSettings
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

object VideoUpscaler {
    /** Skala + penajaman di GPU; audio disalin apa adanya bila memungkinkan. */
    suspend fun run(
        context: Context, uri: Uri, w: Int, h: Int, scale: Float, sharpness: Float, output: File,
        onProgress: (Float) -> Unit,
    ): ExportResult = withContext(Dispatchers.Main) {   // Transformer wajib di main thread
        suspendCancellableCoroutine { cont ->
            // Bitrate default terlalu hemat sehingga detail hilang lagi saat dikodekan.
            val bitrate = (w.toLong() * h * 30 * 0.18).toLong().coerceIn(6_000_000L, 60_000_000L).toInt()
            val encoder = DefaultEncoderFactory.Builder(context)
                .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                .build()
            val transformer = Transformer.Builder(context)
                .setEncoderFactory(encoder)
                .setVideoMimeType(if (h.coerceAtMost(w) >= 1440 && hasHevc()) MimeTypes.VIDEO_H265 else MimeTypes.VIDEO_H264)
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                        cont.resume(exportResult)
                    }

                    override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                        cont.resumeWithException(exportException)
                    }
                })
                .build()

            val item = EditedMediaItem.Builder(MediaItem.fromUri(uri))
                .setEffects(
                    Effects(
                        emptyList(),
                        listOf(
                            Presentation.createForWidthAndHeight(w, h, Presentation.LAYOUT_SCALE_TO_FIT),
                            SharpenEffect(sharpness, scale),
                        ),
                    )
                )
                .build()
            val composition = Composition.Builder(EditedMediaItemSequence(listOf(item)))
                .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
                .build()

            transformer.start(composition, output.absolutePath)

            val poll = kotlinx.coroutines.CoroutineScope(Dispatchers.Main).launch {
                val holder = ProgressHolder()
                while (isActive && cont.isActive) {
                    if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                        onProgress(holder.progress / 100f)
                    }
                    delay(300)
                }
            }
            cont.invokeOnCancellation {
                poll.cancel()
                android.os.Handler(android.os.Looper.getMainLooper()).post { transformer.cancel() }
            }
        }
    }

    private fun hasHevc() = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { info ->
        info.isEncoder && info.supportedTypes.any { it.equals(MimeTypes.VIDEO_H265, ignoreCase = true) }
    }
}

private class SharpenEffect(private val strength: Float, private val scale: Float) : GlEffect {
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram =
        SharpenProgram(useHdr, strength, scale)
}

private class SharpenProgram(useHdr: Boolean, private val strength: Float, private val scale: Float) :
    BaseGlShaderProgram(useHdr, 1) {

    private val program = try {
        GlProgram(VERTEX, FRAGMENT).apply {
            setBufferAttribute("aPos", GlUtil.getNormalizedCoordinateBounds(), GlUtil.HOMOGENEOUS_COORDINATE_VECTOR_SIZE)
        }
    } catch (e: GlUtil.GlException) {
        throw VideoFrameProcessingException(e)
    }
    private var texel = floatArrayOf(0f, 0f)

    override fun configure(inputWidth: Int, inputHeight: Int): Size {
        // Jarak sampel mengikuti faktor perbesaran: tepi yang melebar tetap terdeteksi.
        val radius = (scale * 0.8f).coerceIn(1f, 2.5f)
        texel = floatArrayOf(radius / inputWidth, radius / inputHeight)
        return Size(inputWidth, inputHeight)
    }

    override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
        try {
            program.use()
            program.setSamplerTexIdUniform("uTex", inputTexId, 0)
            program.setFloatsUniform("uTexel", texel)
            program.setFloatUniform("uStrength", strength)
            program.bindAttributesAndUniforms()
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            GlUtil.checkGlError()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e, presentationTimeUs)
        }
    }

    override fun release() {
        super.release()
        try {
            program.delete()
        } catch (e: GlUtil.GlException) {
            throw VideoFrameProcessingException(e)
        }
    }

    private companion object {
        const val VERTEX = """
            attribute vec4 aPos;
            varying vec2 vUv;
            void main() {
              gl_Position = aPos;
              vUv = aPos.xy * 0.5 + 0.5;
            }
        """

        // Penajaman adaptif: hasil dibatasi nilai tetangga supaya tidak muncul halo.
        const val FRAGMENT = """
            precision mediump float;
            uniform sampler2D uTex;
            uniform vec2 uTexel;
            uniform float uStrength;
            varying vec2 vUv;
            void main() {
              vec3 c = texture2D(uTex, vUv).rgb;
              vec3 l = texture2D(uTex, vUv - vec2(uTexel.x, 0.0)).rgb;
              vec3 r = texture2D(uTex, vUv + vec2(uTexel.x, 0.0)).rgb;
              vec3 t = texture2D(uTex, vUv + vec2(0.0, uTexel.y)).rgb;
              vec3 b = texture2D(uTex, vUv - vec2(0.0, uTexel.y)).rgb;
              vec3 d1 = texture2D(uTex, vUv + uTexel * 0.7).rgb;
              vec3 d2 = texture2D(uTex, vUv - uTexel * 0.7).rgb;
              vec3 d3 = texture2D(uTex, vUv + vec2(uTexel.x, -uTexel.y) * 0.7).rgb;
              vec3 d4 = texture2D(uTex, vUv + vec2(-uTexel.x, uTexel.y) * 0.7).rgb;
              vec3 blur = (l + r + t + b + d1 + d2 + d3 + d4) / 8.0;
              vec3 lo = min(c, min(min(l, r), min(t, b)));
              vec3 hi = max(c, max(max(l, r), max(t, b)));
              vec3 detail = c - blur;
              // Abaikan beda yang sangat kecil supaya noise tidak ikut dipertegas.
              detail *= smoothstep(0.004, 0.03, length(detail));
              vec3 s = c + detail * uStrength * 2.5;
              gl_FragColor = vec4(clamp(s, lo - 0.06, hi + 0.06), 1.0);
            }
        """
    }
}
