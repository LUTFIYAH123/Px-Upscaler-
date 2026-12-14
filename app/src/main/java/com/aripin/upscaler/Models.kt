package com.aripin.upscaler

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class Source(val width: Int, val height: Int, val isVideo: Boolean)

/** Pilihan resolusi: kelipatan (factor) atau sisi pendek (shortSide). */
data class Target(val label: String, val factor: Float? = null, val shortSide: Int? = null) {
    fun size(src: Source): Pair<Int, Int> {
        val scale = factor ?: (shortSide!!.toFloat() / min(src.width, src.height))
        var w = (src.width * scale).roundToInt()
        var h = (src.height * scale).roundToInt()
        if (src.isVideo) { w -= w % 2; h -= h % 2 }   // encoder butuh angka genap
        return w to h
    }

    /** null = bisa dipakai, selain itu alasan kenapa tidak bisa. */
    fun blockedReason(src: Source): String? {
        val (w, h) = size(src)
        return when {
            w.toLong() * h <= src.width.toLong() * src.height -> "tidak lebih besar dari asli"
            src.isVideo && (max(w, h) > 4096 || w.toLong() * h > 3840L * 2160) -> "melebihi 4K"
            !src.isVideo && w.toLong() * h > MAX_IMAGE_PIXELS -> "terlalu besar untuk memori HP"
            else -> null
        }
    }

    companion object {
        const val MAX_IMAGE_PIXELS = 24_000_000L
        private val presets = listOf(
            Target("HD 720p", shortSide = 720),
            Target("Full HD 1080p", shortSide = 1080),
            Target("2K 1440p", shortSide = 1440),
            Target("4K 2160p", shortSide = 2160),
        )

        fun optionsFor(src: Source) =
            if (src.isVideo) presets
            else listOf(Target("2x", factor = 2f), Target("4x", factor = 4f)) + presets
    }
}
