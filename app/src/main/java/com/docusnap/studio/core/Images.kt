package com.docusnap.studio.core

import android.content.Context
import android.graphics.*
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import kotlin.math.roundToInt

/** ImageDecoder applies the photo's EXIF rotation itself. */
fun loadBitmap(ctx: Context, uri: Uri, max: Int = 2400): Bitmap =
    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        val iw = info.size.width.coerceAtLeast(1)
        val ih = info.size.height.coerceAtLeast(1)
        val s = minOf(1f, max.toFloat() / maxOf(iw, ih).toFloat())
        d.setTargetSize(
            (iw * s).toInt().coerceAtLeast(1),
            (ih * s).toInt().coerceAtLeast(1)
        )
    }

/** Corners in order: top-left, top-right, bottom-right, bottom-left. */
fun isConvex(c: List<Offset>) = (0..3).all { i ->
    val a = c[i]; val b = c[(i + 1) % 4]; val d = c[(i + 2) % 4]
    (b.x - a.x) * (d.y - b.y) - (b.y - a.y) * (d.x - b.x) > 0
}

fun warp(src: Bitmap, c: List<Offset>, filter: FloatArray?): Bitmap {
    fun len(a: Int, b: Int) = (c[a] - c[b]).getDistance()
    var w = maxOf(len(0, 1), len(3, 2)).roundToInt().coerceAtLeast(1)
    var h = maxOf(len(0, 3), len(1, 2)).roundToInt().coerceAtLeast(1)
    val maxSide = 4096
    if (maxOf(w, h) > maxSide) {
        val sc = maxSide.toFloat() / maxOf(w, h).toFloat()
        w = (w * sc).roundToInt().coerceAtLeast(1)
        h = (h * sc).roundToInt().coerceAtLeast(1)
    }
    val from = c.flatMap { listOf(it.x, it.y) }.toFloatArray()
    val to = floatArrayOf(0f, 0f, w.toFloat(), 0f, w.toFloat(), h.toFloat(), 0f, h.toFloat())
    val m = Matrix()
    if (!m.setPolyToPoly(from, 0, to, 0, 4)) return src
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    if (filter != null) paint.colorFilter = ColorMatrixColorFilter(filter)
    Canvas(out).drawBitmap(src, m, paint)
    return out
}
