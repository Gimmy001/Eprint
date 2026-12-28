package com.docusnap.studio.core

import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import java.nio.FloatBuffer
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pro-grade, 60fps hardware-accelerated + AI-refined background removal engine for Eprint.
 * Key upgrades for studio-quality cutouts:
 * - Tight smooth confidence curve (0.50..0.70) to remove wall halo fringes
 * - Edge color decontamination (pulls semi-transparent edge RGB from solid interior pixels)
 * - Automatic 1px stray dust/spur cleanup
 * - Zero-lag hardware Canvas strokes (PorterDuff.Mode.CLEAR / BitmapShader + BlurMaskFilter)
 * - AI-protected Magic brush & AI-guarded 8-way BFS Color Tap with textured-wall cleanup
 */
object BgRemoverEngine {

    fun prepareOriginal(src: Bitmap, maxLongestEdge: Int = 1600): Bitmap {
        val longest = max(src.width, src.height)
        val scaled = if (longest > maxLongestEdge) {
            val ratio = maxLongestEdge.toFloat() / longest.toFloat()
            val nw = (src.width * ratio).roundToInt().coerceAtLeast(1)
            val nh = (src.height * ratio).roundToInt().coerceAtLeast(1)
            Bitmap.createScaledBitmap(src, nw, nh, true)
        } else {
            src
        }
        return scaled.copy(Bitmap.Config.ARGB_8888, false)
    }

    fun createWorkingCopy(original: Bitmap): Bitmap =
        original.copy(Bitmap.Config.ARGB_8888, true).apply { setHasAlpha(true) }

    fun compressSnapshot(bitmap: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        return out.toByteArray()
    }

    fun decodeSnapshot(bytes: ByteArray): Bitmap? =
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inMutable = true
        })?.also { it.setHasAlpha(true) }

    fun extractConfidenceArray(buffer: FloatBuffer, width: Int, height: Int): FloatArray {
        val total = width * height
        val arr = FloatArray(total)
        buffer.rewind()
        for (i in 0 until total) {
            arr[i] = if (buffer.hasRemaining()) buffer.get().coerceIn(0f, 1f) else 0f
        }
        return arr
    }

    /**
     * Build a clean, edge-decontaminated foreground subject layer from ML Kit confidence scores.
     */
    fun buildCleanSubjectLayer(
        original: Bitmap,
        subjectMask: FloatArray,
        lowCut: Float = 0.50f,
        highCut: Float = 0.70f
    ): Bitmap {
        val w = original.width
        val h = original.height
        val total = w * h
        val origPx = IntArray(total)
        val outPx = IntArray(total)
        original.getPixels(origPx, 0, w, 0, 0, w, h)
        val span = (highCut - lowCut).coerceAtLeast(0.05f)

        // 1) Crisp smooth alpha matte
        for (i in 0 until total) {
            val conf = if (i < subjectMask.size) subjectMask[i] else 0f
            if (conf <= lowCut) {
                outPx[i] = 0
                continue
            }
            val px = origPx[i]
            val srcA = Color.alpha(px)
            val alpha = if (conf >= highCut) srcA else {
                val t = ((conf - lowCut) / span).coerceIn(0f, 1f)
                // Smoothstep curve for natural hair & shoulder transition
                val smooth = t * t * (3f - 2f * t)
                (srcA * smooth).roundToInt().coerceIn(0, 255)
            }
            outPx[i] = if (alpha <= 10) 0 else Color.argb(alpha, Color.red(px), Color.green(px), Color.blue(px))
        }

        // 2) Edge color decontamination (removes faint blue/green wall bleed around hair & shoulders)
        if (w > 4 && h > 4) {
            val refined = outPx.copyOf()
            val dirs = intArrayOf(-1, 1, -w, w, -w - 1, -w + 1, w - 1, w + 1)
            for (y in 2 until h - 2) {
                val row = y * w
                for (x in 2 until w - 2) {
                    val idx = row + x
                    val px = outPx[idx]
                    val a = Color.alpha(px)
                    if (a == 0 || a >= 235) continue

                    // Average nearby solid foreground interior RGB
                    var rSum = 0; var gSum = 0; var bSum = 0; var cnt = 0
                    for (d in dirs) {
                        val nPx = outPx[idx + d]
                        if (Color.alpha(nPx) >= 220) {
                            rSum += Color.red(nPx)
                            gSum += Color.green(nPx)
                            bSum += Color.blue(nPx)
                            cnt++
                        }
                    }
                    if (cnt == 0) {
                        // Tiny stray speck detached from subject body -> clear it
                        refined[idx] = 0
                    } else {
                        val nr = rSum / cnt
                        val ng = gSum / cnt
                        val nb = bSum / cnt
                        // Pull edge color 65% toward true subject interior color
                        val r = (Color.red(px) * 0.35f + nr * 0.65f).roundToInt().coerceIn(0, 255)
                        val g = (Color.green(px) * 0.35f + ng * 0.65f).roundToInt().coerceIn(0, 255)
                        val b = (Color.blue(px) * 0.35f + nb * 0.65f).roundToInt().coerceIn(0, 255)
                        refined[idx] = Color.argb(a, r, g, b)
                    }
                }
            }
            return Bitmap.createBitmap(refined, w, h, Bitmap.Config.ARGB_8888).apply { setHasAlpha(true) }
        }

        return Bitmap.createBitmap(outPx, w, h, Bitmap.Config.ARGB_8888).apply { setHasAlpha(true) }
    }

    /** Replace [working] with the clean AI subject cutout layer. */
    fun applySubjectCutout(working: Bitmap, subjectLayer: Bitmap) {
        val cv = Canvas(working)
        cv.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        cv.drawBitmap(subjectLayer, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    }

    /** Remove isolated floating alpha dust/spurs and contract halo edges (`level` 1..3). */
    fun smoothAndTrimEdges(working: Bitmap, level: Int) {
        val passes = level.coerceIn(1, 3)
        val w = working.width
        val h = working.height
        if (w <= 2 || h <= 2) return
        var cur = IntArray(w * h)
        working.getPixels(cur, 0, w, 0, 0, w, h)

        repeat(passes) {
            val next = cur.copyOf()
            for (y in 1 until h - 1) {
                val row = y * w
                for (x in 1 until w - 1) {
                    val idx = row + x
                    val px = cur[idx]
                    val a = Color.alpha(px)
                    if (a == 0) continue

                    val l = cur[idx - 1]; val r = cur[idx + 1]
                    val u = cur[idx - w]; val d = cur[idx + w]
                    var zeros = 0
                    if (Color.alpha(l) == 0) zeros++
                    if (Color.alpha(r) == 0) zeros++
                    if (Color.alpha(u) == 0) zeros++
                    if (Color.alpha(d) == 0) zeros++

                    if (zeros >= 3) {
                        next[idx] = 0
                    } else if (zeros >= 1) {
                        val factor = if (a < 210) 0.22f else 0.60f
                        val newA = (a * factor).roundToInt().coerceIn(0, 255)
                        if (newA <= 20) {
                            next[idx] = 0
                        } else {
                            // Decontaminate RGB toward opaque neighbor
                            var rs = 0; var gs = 0; var bs = 0; var c = 0
                            for (n in intArrayOf(l, r, u, d)) {
                                if (Color.alpha(n) >= 220) {
                                    rs += Color.red(n); gs += Color.green(n); bs += Color.blue(n); c++
                                }
                            }
                            if (c > 0) {
                                val nr = ((Color.red(px) * 0.4f) + (rs / c) * 0.6f).roundToInt().coerceIn(0, 255)
                                val ng = ((Color.green(px) * 0.4f) + (gs / c) * 0.6f).roundToInt().coerceIn(0, 255)
                                val nb = ((Color.blue(px) * 0.4f) + (bs / c) * 0.6f).roundToInt().coerceIn(0, 255)
                                next[idx] = Color.argb(newA, nr, ng, nb)
                            } else {
                                next[idx] = Color.argb(newA, Color.red(px), Color.green(px), Color.blue(px))
                            }
                        }
                    }
                }
            }
            cur = next
        }
        working.setPixels(cur, 0, w, 0, 0, w, h)
    }

    fun buildErasePaint(diameterPx: Float, softnessFraction: Float): Paint {
        val d = diameterPx.coerceAtLeast(1f)
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isDither = true
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = d
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            val blur = d * softnessFraction.coerceIn(0f, 0.5f) * 0.65f
            if (blur >= 0.8f) maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        }
    }

    fun buildRepairPaint(original: Bitmap, diameterPx: Float, softnessFraction: Float): Paint {
        val d = diameterPx.coerceAtLeast(1f)
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isDither = true
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = d
            shader = BitmapShader(original, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val blur = d * softnessFraction.coerceIn(0f, 0.5f) * 0.65f
            if (blur >= 0.8f) maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        }
    }

    fun drawSmoothStroke(working: Bitmap, path: Path, paint: Paint) {
        Canvas(working).drawPath(path, paint)
    }

    fun drawMagicProtectedStroke(
        working: Bitmap,
        path: Path,
        bounds: RectF,
        erasePaint: Paint,
        subjectLayer: Bitmap
    ) {
        val cv = Canvas(working)
        cv.drawPath(path, erasePaint)
        val pad = erasePaint.strokeWidth.toInt() + 6
        val rect = Rect(
            max(0, floor(bounds.left).toInt() - pad),
            max(0, floor(bounds.top).toInt() - pad),
            min(working.width, ceil(bounds.right).toInt() + pad),
            min(working.height, ceil(bounds.bottom).toInt() + pad)
        )
        if (rect.width() > 0 && rect.height() > 0) {
            cv.drawBitmap(subjectLayer, rect, rect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        }
    }

    fun drawColorFallbackErase(
        working: Bitmap,
        cx: Float,
        cy: Float,
        radiusPx: Float,
        targetR: Int,
        targetG: Int,
        targetB: Int,
        threshold: Float
    ) {
        val w = working.width; val h = working.height
        val r = radiusPx.coerceAtLeast(2f)
        val minX = max(0, floor(cx - r).toInt()); val maxX = min(w - 1, ceil(cx + r).toInt())
        val minY = max(0, floor(cy - r).toInt()); val maxY = min(h - 1, ceil(cy + r).toInt())
        val bw = maxX - minX + 1; val bh = maxY - minY + 1
        if (bw <= 0 || bh <= 0) return

        val patch = IntArray(bw * bh)
        working.getPixels(patch, 0, bw, minX, minY, bw, bh)
        val rSq = r * r
        val thrSq = threshold * threshold
        val featherLimit = threshold * 1.32f
        val featherSq = featherLimit * featherLimit
        var changed = false

        for (ly in 0 until bh) {
            val dy = (minY + ly) - cy
            val rowOff = ly * bw
            for (lx in 0 until bw) {
                val dx = (minX + lx) - cx
                if (dx * dx + dy * dy > rSq) continue
                val idx = rowOff + lx
                val px = patch[idx]
                val a = Color.alpha(px)
                if (a == 0) continue
                val dr = Color.red(px) - targetR
                val dg = Color.green(px) - targetG
                val db = Color.blue(px) - targetB
                val dSq = (dr * dr + dg * dg + db * db).toFloat()
                if (dSq <= thrSq) {
                    patch[idx] = 0
                    changed = true
                } else if (dSq <= featherSq) {
                    val t = ((sqrt(dSq) - threshold) / (featherLimit - threshold).coerceAtLeast(1f)).coerceIn(0f, 1f)
                    val newA = (a * t).roundToInt().coerceIn(0, a)
                    patch[idx] = if (newA <= 4) 0 else Color.argb(newA, Color.red(px), Color.green(px), Color.blue(px))
                    changed = true
                }
            }
        }
        if (changed) working.setPixels(patch, 0, bw, minX, minY, bw, bh)
    }

    /** AI-guarded 8-way BFS flood-fill + disconnected textured-wall speck cleanup outside subject mask. */
    fun autoFloodFillErase(
        working: Bitmap,
        startX: Int,
        startY: Int,
        threshold: Float,
        subjectMask: FloatArray? = null
    ): Int {
        val w = working.width; val h = working.height
        if (startX !in 0 until w || startY !in 0 until h) return 0
        val total = w * h
        val pixels = IntArray(total)
        working.getPixels(pixels, 0, w, 0, 0, w, h)

        val seedIdx = startY * w + startX
        val seedPx = pixels[seedIdx]
        if (Color.alpha(seedPx) < 12) return 0

        val hasMask = subjectMask != null && subjectMask.size == total
        val seedIsBackground = hasMask && (subjectMask!![seedIdx] < 0.48f)

        val r0 = Color.red(seedPx); val g0 = Color.green(seedPx); val b0 = Color.blue(seedPx)
        val thrSq = threshold * threshold
        val featherLimit = threshold * 1.3f
        val featherSq = featherLimit * featherLimit

        val visited = BooleanArray(total)
        val queue = IntArray(total)
        var head = 0; var tail = 0
        visited[seedIdx] = true
        queue[tail++] = seedIdx
        var erased = 0
        val dxs = intArrayOf(-1, 0, 1, -1, 1, -1, 0, 1)
        val dys = intArrayOf(-1, -1, -1, 0, 0, 1, 1, 1)

        while (head < tail) {
            val idx = queue[head++]
            val x = idx % w; val y = idx / w
            val px = pixels[idx]
            val a = Color.alpha(px)
            if (a < 8) continue
            if (seedIsBackground && hasMask && subjectMask!![idx] >= 0.48f) continue

            val dr = Color.red(px) - r0
            val dg = Color.green(px) - g0
            val db = Color.blue(px) - b0
            val distSq = (dr * dr + dg * dg + db * db).toFloat()
            if (distSq <= thrSq) {
                pixels[idx] = 0
                erased++
                for (d in 0 until 8) {
                    val nx = x + dxs[d]; val ny = y + dys[d]
                    if (nx in 0 until w && ny in 0 until h) {
                        val nIdx = ny * w + nx
                        if (!visited[nIdx]) {
                            visited[nIdx] = true
                            queue[tail++] = nIdx
                        }
                    }
                }
            } else if (distSq <= featherSq && !(seedIsBackground && hasMask && subjectMask!![idx] >= 0.48f)) {
                val t = ((sqrt(distSq) - threshold) / (featherLimit - threshold).coerceAtLeast(1f)).coerceIn(0f, 1f)
                val softA = (a * t).roundToInt().coerceIn(0, a)
                pixels[idx] = if (softA <= 4) 0 else Color.argb(softA, Color.red(px), Color.green(px), Color.blue(px))
            }
        }

        // Remove disconnected textured-wall specks strictly outside the AI subject mask
        if (seedIsBackground && hasMask) {
            val gThr = threshold * 1.15f
            val gThrSq = gThr * gThr
            for (i in 0 until total) {
                val px = pixels[i]
                if (Color.alpha(px) < 8) continue
                if (subjectMask!![i] >= 0.48f) continue
                val dr = Color.red(px) - r0
                val dg = Color.green(px) - g0
                val db = Color.blue(px) - b0
                if (dr * dr + dg * dg + db * db <= gThrSq) {
                    pixels[i] = 0
                    erased++
                }
            }
        }

        if (erased > 0) working.setPixels(pixels, 0, w, 0, 0, w, h)
        return erased
    }

    /**
     * Save cutout directly to Pictures/Eprint via MediaStore:
     * - Transparent (`bgColorInt == null`): lossless PNG
     * - Solid background (`bgColorInt != null`): crisp 96% quality JPG
     */
    fun saveCutoutToGallery(ctx: Context, working: Bitmap, bgColorInt: Int?): String {
        val isPng = bgColorInt == null
        val displayName = if (isPng) "Eprint_Cutout_${System.currentTimeMillis()}.png" else "Eprint_BG_${System.currentTimeMillis()}.jpg"
        val mime = if (isPng) "image/png" else "image/jpeg"

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Eprint")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Could not create file")
        try {
            resolver.openOutputStream(uri)!!.use { out ->
                if (isPng) {
                    working.compress(Bitmap.CompressFormat.PNG, 100, out)
                } else {
                    val flat = Bitmap.createBitmap(working.width, working.height, Bitmap.Config.ARGB_8888)
                    val cv = Canvas(flat)
                    cv.drawColor(bgColorInt!!)
                    cv.drawBitmap(working, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    flat.compress(Bitmap.CompressFormat.JPEG, 96, out)
                    flat.recycle()
                }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return if (isPng) "Saved transparent PNG to Pictures/Eprint" else "Saved HD JPG to Pictures/Eprint"
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }
}
