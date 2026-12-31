package com.photosweep.app.ml

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.net.Uri
import android.util.Size
import android.content.ContentUris
import android.provider.MediaStore

/** 把 MediaStore 图片解码成“白底、无透明通道”的缩略位图 */
object ThumbLoader {

    fun uriOf(id: Long): Uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id)

    fun load(context: Context, id: Long): Bitmap {
        val uri = uriOf(id)
        val raw: Bitmap = try {
            context.contentResolver.loadThumbnail(uri, Size(512, 512), null)
        } catch (_: Throwable) {
            decodeSampled(context, uri) ?: throw IllegalStateException("无法解码图片 $id")
        }
        return flattenOnWhite(raw)
    }

    private fun decodeSampled(context: Context, uri: Uri): Bitmap? {
        val cr = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 1024) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        return cr.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }

    /** 透明通道（PNG/WebP 截图等）统一铺到白底，保证与训练时 RGB 输入一致 */
    private fun flattenOnWhite(src: Bitmap): Bitmap {
        if (!src.hasAlpha()) return src
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        c.drawColor(Color.WHITE)
        c.drawBitmap(src, 0f, 0f, null)
        if (src !== out) src.recycle()
        return out
    }
}
