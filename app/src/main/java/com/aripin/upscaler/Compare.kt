package com.aripin.upscaler

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.min
import kotlin.math.roundToInt

/** Potongan yang diperbesar: kiri = asli, kanan = hasil. Geser gambar untuk pindah area. */
@Composable
fun Compare(before: Bitmap, after: Bitmap) {
    var center by remember(after) { mutableStateOf(Offset(0.5f, 0.5f)) }
    var zoom by remember(after) { mutableStateOf(2f) }
    var split by remember(after) { mutableStateOf(0.5f) }
    var viewWidth by remember { mutableStateOf(1) }

    val side = (viewWidth / zoom).roundToInt().coerceIn(1, min(after.width, after.height))
    val left = (center.x * after.width - side / 2f).coerceIn(0f, (after.width - side).toFloat())
    val top = (center.y * after.height - side / 2f).coerceIn(0f, (after.height - side).toFloat())

    fun crop(source: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        val matrix = Matrix().apply {
            setScale(after.width.toFloat() / source.width, after.height.toFloat() / source.height)
            postTranslate(-left, -top)
        }
        Canvas(out).drawBitmap(source, matrix, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }
    val a = remember(before, after, left, top, side) { crop(before).asImageBitmap() }
    val b = remember(after, left, top, side) { crop(after).asImageBitmap() }

    Text("Kiri: asli  |  Kanan: hasil. Geser gambar untuk melihat area lain.")
    androidx.compose.foundation.Canvas(
        Modifier.fillMaxWidth().aspectRatio(1f).clipToBounds().pointerInput(after, zoom) {
            detectDragGestures { change, drag ->
                change.consume()
                val perPixel = 1f / zoom
                center = Offset(
                    (center.x - drag.x * perPixel / after.width).coerceIn(0f, 1f),
                    (center.y - drag.y * perPixel / after.height).coerceIn(0f, 1f),
                )
            }
        }
    ) {
        viewWidth = size.width.roundToInt()
        val dst = IntSize(size.width.roundToInt(), size.height.roundToInt())
        drawImage(b, dstSize = dst)
        clipRect(right = size.width * split) { drawImage(a, dstSize = dst) }
        drawLine(Color.White, Offset(size.width * split, 0f), Offset(size.width * split, size.height), 3f)
    }
    Slider(value = split, onValueChange = { split = it })
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(1f, 2f, 4f).forEach { z ->
            FilterChip(zoom == z, { zoom = z }, { Text("Zoom ${(z * 100).toInt()}%") })
        }
    }
}
