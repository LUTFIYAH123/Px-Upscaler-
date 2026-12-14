package com.aripin.upscaler

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import kotlinx.coroutines.ensureActive
import java.nio.FloatBuffer
import kotlin.coroutines.coroutineContext
import kotlin.math.min

object ImageUpscaler {
    private const val TILE = 128
    private const val PAD = 10
    private const val SCALE = 4

    /** ImageDecoder sudah menerapkan rotasi EXIF. */
    fun decode(context: Context, uri: Uri): Bitmap =
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { d, _, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }.let { if (it.config == Bitmap.Config.ARGB_8888) it else it.copy(Bitmap.Config.ARGB_8888, false) }

    /** AI (Real-ESRGAN x4) per potongan, langsung digambar ke ukuran tujuan agar hemat memori. */
    suspend fun ai(context: Context, src: Bitmap, w: Int, h: Int, onProgress: (Float) -> Unit): Bitmap {
        val env = OrtEnvironment.getEnvironment()
        val model = context.assets.open("realesr.onnx").use { it.readBytes() }
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(min(4, Runtime.getRuntime().availableProcessors()))
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out).apply { drawColor(Color.WHITE) }
        val paint = Paint(Paint.FILTER_BITMAP_FLAG)
        val sx = w.toFloat() / src.width
        val sy = h.toFloat() / src.height
        val cols = (src.width + TILE - 1) / TILE
        val rows = (src.height + TILE - 1) / TILE

        env.createSession(model, options).use { session ->
            for (row in 0 until rows) for (col in 0 until cols) {
                coroutineContext.ensureActive()
                val x0 = col * TILE
                val y0 = row * TILE
                val x1 = min(x0 + TILE, src.width)
                val y1 = min(y0 + TILE, src.height)
                val px0 = maxOf(x0 - PAD, 0)
                val py0 = maxOf(y0 - PAD, 0)
                val pw = min(x1 + PAD, src.width) - px0
                val ph = min(y1 + PAD, src.height) - py0

                val tile = run(env, session, src, px0, py0, pw, ph)
                val from = Rect((x0 - px0) * SCALE, (y0 - py0) * SCALE, (x1 - px0) * SCALE, (y1 - py0) * SCALE)
                canvas.drawBitmap(tile, from, RectF(x0 * sx, y0 * sy, x1 * sx, y1 * sy), paint)
                tile.recycle()
                onProgress((row * cols + col + 1f) / (rows * cols))
            }
        }
        return out
    }

    private fun run(
        env: OrtEnvironment, session: OrtSession, src: Bitmap, x: Int, y: Int, w: Int, h: Int,
    ): Bitmap {
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, x, y, w, h)
        val n = w * h
        val input = FloatArray(n * 3)
        for (i in 0 until n) {
            val c = px[i]
            val a = c ushr 24
            // Area transparan dicampur dengan putih (hasil disimpan sebagai JPEG).
            fun ch(shift: Int) = ((((c shr shift) and 255) * a + 255 * (255 - a)) / 255) / 255f
            input[i] = ch(16)
            input[n + i] = ch(8)
            input[2 * n + i] = ch(0)
        }
        val shape = longArrayOf(1, 3, h.toLong(), w.toLong())
        OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape).use { tensor ->
            session.run(mapOf("input" to tensor)).use { result ->
                val data = (result[0] as OnnxTensor).floatBuffer
                val ow = w * SCALE
                val oh = h * SCALE
                val on = ow * oh
                val pixels = IntArray(on)
                fun v(i: Int) = (data.get(i) * 255f + 0.5f).toInt().coerceIn(0, 255)
                for (i in 0 until on) {
                    pixels[i] = (255 shl 24) or (v(i) shl 16) or (v(on + i) shl 8) or v(2 * on + i)
                }
                return Bitmap.createBitmap(pixels, ow, oh, Bitmap.Config.ARGB_8888)
            }
        }
    }

    /** Mode cepat: perbesar bertahap (maks 2x per langkah) lalu pertajam. Tanpa AI. */
    suspend fun fast(src: Bitmap, w: Int, h: Int, onProgress: (Float) -> Unit): Bitmap {
        var current = src
        while (current.width * 2 < w) {
            coroutineContext.ensureActive()
            val next = Bitmap.createScaledBitmap(current, current.width * 2, current.height * 2, true)
            if (current !== src) current.recycle()
            current = next
        }
        val scaled = Bitmap.createScaledBitmap(current, w, h, true)
        if (current !== src && current !== scaled) current.recycle()
        onProgress(0.4f)
        return sharpen(scaled, 0.5f) { onProgress(0.4f + it * 0.6f) }
    }

    private suspend fun sharpen(src: Bitmap, amount: Float, onProgress: (Float) -> Unit): Bitmap {
        val w = src.width
        val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        var prev = IntArray(w)
        var cur = IntArray(w)
        var next = IntArray(w)
        val row = IntArray(w)
        src.getPixels(cur, 0, w, 0, 0, w, 1)
        cur.copyInto(prev)
        for (y in 0 until h) {
            if (y + 1 < h) src.getPixels(next, 0, w, 0, y + 1, w, 1) else cur.copyInto(next)
            for (x in 0 until w) {
                val c = cur[x]
                val l = cur[maxOf(x - 1, 0)]
                val r = cur[min(x + 1, w - 1)]
                val t = prev[x]
                val b = next[x]
                fun ch(s: Int): Int {
                    val m = (c shr s) and 255
                    val around = ((l shr s) and 255) + ((r shr s) and 255) +
                        ((t shr s) and 255) + ((b shr s) and 255)
                    return (m + amount * (m - around / 4f)).toInt().coerceIn(0, 255)
                }
                row[x] = (c and 0xFF000000.toInt()) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
            }
            out.setPixels(row, 0, w, 0, y, w, 1)
            val free = prev
            prev = cur
            cur = next
            next = free
            if (y % 64 == 0) {
                coroutineContext.ensureActive()
                onProgress(y.toFloat() / h)
            }
        }
        return out
    }
}
