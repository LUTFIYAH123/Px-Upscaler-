package com.aripin.upscaler

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.IOException
import java.io.OutputStream

object MediaSaver {
    fun image(context: Context, bitmap: Bitmap): Uri = save(
        context, MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
        "upscale_${System.currentTimeMillis()}.jpg", "image/jpeg", Environment.DIRECTORY_PICTURES,
    ) { if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) throw IOException("Gagal menulis gambar") }

    fun video(context: Context, file: File): Uri = save(
        context, MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
        "upscale_${System.currentTimeMillis()}.mp4", "video/mp4", Environment.DIRECTORY_MOVIES,
    ) { out -> file.inputStream().use { it.copyTo(out) } }

    private fun save(
        context: Context, collection: Uri, name: String, mime: String, dir: String,
        write: (OutputStream) -> Unit,
    ): Uri {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/Upscaler")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("Gagal membuat file di galeri")
        try {
            resolver.openOutputStream(uri)?.use(write) ?: throw IOException("Gagal membuka file")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Throwable) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }
}
