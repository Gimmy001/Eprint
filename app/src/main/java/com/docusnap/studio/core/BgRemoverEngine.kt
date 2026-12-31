package com.docusnap.studio.core

import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import java.nio.FloatBuffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Zero-lag, zero-lock background removal engine for Eprint.
 * - O(1) incremental Canvas segment strokes for Manual & Repair (60-120fps)
 * - True edge-aware local BFS Magic brush (center dot color sample + contour stopping, NO AI lock)
 * - AI-free 8-way BFS Auto Color flood-fill with soft anti-aliased feather
 * - Optional 1-tap AI Auto cutout with RGB-guided edge refinement & halo decontamination
 * - Non-destructive Step-2 Smooth Edge (0..5) computed from an untouched snapshot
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
        val copied = scaled.copy(Bitmap.Config.ARGB_8888, false)
        if (scaled !== src) scaled.recycle()
        return copied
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
     * Optional 1-tap AI cutout with RGB-guided boundary refinement & edge color decontamination.
     * Applied once to [working] — NEVER locks subsequent Magic / Auto Color / Manual / Repair edits.
     */
    fun buildCleanSubjectLayer(
        original: Bitmap,
        subjectMask: FloatArray,
        lowCut: Float = 0.44f,
        highCut: Float = 0.72f
    ): Bitmap {
        val w = original.width
        val h = original.height
        val total = w * h
        val origPx = IntArray(total)
        val alphaArr = FloatArray(total)
        original.getPixels(origPx, 0, w, 0, 0, w, h)
        val span = (highCut - lowCut).coerceAtLeast(0.05f)

        // 1) Initial smoothstep alpha matte
        for (i in 0 until total) {
            val conf = if (i < subjectMask.size) subjectMask[i] else 0f
            alphaArr[i] = when {
                conf <= lowCut -> 0f
                conf >= highCut -> 1f
                else -> {
                    val t = ((conf - lowCut) / span).coerceIn(0f, 1f)
                    t * t * (3f - 2f * t)
                }
            }
        }

        // 2) Lightweight RGB-guided edge snapping on transition band only (smooths low-res mask bumps)
        val refinedAlpha = alphaArr.copyOf()
        if (w > 4 && h > 4) {
            val sigmaColorSq = 28f * 28f * 3f
            for (y in 2 until h - 2) {
                val row = y * w
                for (x in 2 until w - 2) {
                    val idx = row + x
                    val conf = if (idx < subjectMask.size) subjectMask[idx] else 0f
                    if (conf < 0.15f || conf > 0.88f) continue

                    val cPx = origPx[idx]
                    val cr = Color.red(cPx); val cg = Color.green(cPx); val cb = Color.blue(cPx)
                    var wSum = 0f
                    var aSum = 0f
                    for (dy in -2..2) {
                        val nRow = (y + dy) * w
                        for (dx in -2..2) {
                            val nIdx = nRow + x + dx
                            val nPx = origPx[nIdx]
                            val dr = Color.red(nPx) - cr
                            val dg = Color.green(nPx) - cg
                            val db = Color.blue(nPx) - cb
                            val colDistSq = (dr * dr + dg * dg + db * db).toFloat()
                            val spatial = 1f / (1f + (dx * dx + dy * dy) * 0.35f)
                            val weight = spatial * (1f / (1f + colDistSq / sigmaColorSq))
                            wSum += weight
                            aSum += alphaArr[nIdx] * weight
                        }
                    }
                    if (wSum > 0f) {
                        val guided = (aSum / wSum).coerceIn(0f, 1f)
                        refinedAlpha[idx] = guided * 0.72f + alphaArr[idx] * 0.28f
                    }
                }
            }
        }

        // 3) Pack pixels with clean alpha threshold
        val outPx = IntArray(total)
        for (i in 0 until total) {
            val px = origPx[i]
            val a = (Color.alpha(px) * refinedAlpha[i]).roundToInt().coerceIn(0, 255)
            outPx[i] = if (a <= 10) 0 else Color.argb(a, Color.red(px), Color.green(px), Color.blue(px))
        }

        // 4) Edge RGB color decontamination + stray 1px speck cleanup
        if (w > 4 && h > 4) {
            val finalPx = outPx.copyOf()
            val dirs = intArrayOf(-1, 1, -w, w, -w - 1, -w + 1, w - 1, w + 1)
            for (y in 2 until h - 2) {
                val row = y * w
                for (x in 2 until w - 2) {
                    val idx = row + x
                    val px = outPx[idx]
                    val a = Color.alpha(px)
                    if (a == 0 || a >= 238) continue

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
                        finalPx[idx] = 0
                    } else {
                        val nr = rSum / cnt; val ng = gSum / cnt; val nb = bSum / cnt
                        val r = (Color.red(px) * 0.32f + nr * 0.68f).roundToInt().coerceIn(0, 255)
                        val g = (Color.green(px) * 0.32f + ng * 0.68f).roundToInt().coerceIn(0, 255)
                        val b = (Color.blue(px) * 0.32f + nb * 0.68f).roundToInt().coerceIn(0, 255)
                        finalPx[idx] = Color.argb(a, r, g, b)
                    }
                }
            }
            return Bitmap.createBitmap(finalPx, w, h, Bitmap.Config.ARGB_8888).apply { setHasAlpha(true) }
        }

        return Bitmap.createBitmap(outPx, w, h, Bitmap.Config.ARGB_8888).apply { setHasAlpha(true) }
    }

    /** Replace [working] with the AI cutout pixels (no permanent lock afterwards). */
    fun applySubjectCutout(working: Bitmap, subjectLayer: Bitmap) {
        val cv = Canvas(working)
        cv.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        cv.drawBitmap(subjectLayer, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    }

    /** O(1) brush paint for Manual erase. */
    fun buildErasePaint(diameterPx: Float, softnessFraction: Float): Paint {
        val d = diameterPx.coerceAtLeast(1f)
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isDither = true
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = d
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            val blur = d * softnessFraction.coerceIn(0f, 0.5f) * 0.6f
            if (blur >= 0.8f) maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        }
    }

    /** O(1) brush paint for Repair (restores exact original pixels). */
    fun buildRepairPaint(original: Bitmap, diameterPx: Float, softnessFraction: Float): Paint {
        val d = diameterPx.coerceAtLeast(1f)
        return Paint(Paint.ANTI_ALIAS_FLAG).apply {
            isDither = true
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = d
            shader = BitmapShader(original, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            val blur = d * softnessFraction.coerceIn(0f, 0.5f) * 0.6f
            if (blur >= 0.8f) maskFilter = BlurMaskFilter(blur, BlurMaskFilter.Blur.NORMAL)
        }
    }

    /** Constant-time O(1) incremental stroke segment — zero lag even on long drags. */
    fun drawSegment(working: Bitmap, x0: Float, y0: Float, x1: Float, y1: Float, paint: Paint) {
        val cv = Canvas(working)
        if (abs(x1 - x0) < 0.25f && abs(y1 - y0) < 0.25f) {
            cv.drawPoint(x0, y0, paint)
        } else {
            cv.drawLine(x0, y0, x1, y1, paint)
        }
    }

    /**
     * True edge-aware Magic eraser (NO AI lock):
     * Interpolates centers from (x0, y0) to (x1, y1). At each center dot, samples the pixel RGB
     * and runs a fast local 8-way BFS flood-fill strictly inside [outerRadiusPx], stopping cleanly
     * at contrasting edges (cheek, hair, shirt). If the center dot sits on skin/shirt, it erases
     * skin/shirt too — 100% user control!
     */
    fun magicEraseAlongLine(
        working: Bitmap,
        x0: Float,
        y0: Float,
        x1: Float,
        y1: Float,
        outerRadiusPx: Float,
        threshold: Float
    ): Boolean {
        val r = outerRadiusPx.coerceIn(4f, 140f)
        val dist = hypot((x1 - x0).toDouble(), (y1 - y0).toDouble()).toFloat()
        val step = max(2.5f, r * 0.24f)
        val steps = max(1, ceil(dist / step).toInt()).coerceAtMost(24)
        var anyChanged = false
        for (s in 0..steps) {
            val t = if (steps == 0) 0f else s.toFloat() / steps.toFloat()
            val cx = x0 + (x1 - x0) * t
            val cy = y0 + (y1 - y0) * t
            if (magicEraseAt(working, cx, cy, r, threshold)) anyChanged = true
        }
        return anyChanged
    }

    private fun magicEraseAt(
        working: Bitmap,
        cx: Float,
        cy: Float,
        radiusPx: Float,
        threshold: Float
    ): Boolean {
        val w = working.width; val h = working.height
        val sx = cx.roundToInt()
        val sy = cy.roundToInt()
        if (sx !in 0 until w || sy !in 0 until h) return false

        val seedPx = working.getPixel(sx, sy)
        if (Color.alpha(seedPx) < 12) return false

        val r = radiusPx.coerceIn(4f, 140f)
        val minX = max(0, floor(cx - r).toInt()); val maxX = min(w - 1, ceil(cx + r).toInt())
        val minY = max(0, floor(cy - r).toInt()); val maxY = min(h - 1, ceil(cy + r).toInt())
        val bw = maxX - minX + 1; val bh = maxY - minY + 1
        if (bw <= 0 || bh <= 0) return false

        val total = bw * bh
        val patch = IntArray(total)
        working.getPixels(patch, 0, bw, minX, minY, bw, bh)

        val lStartX = sx - minX
        val lStartY = sy - minY
        if (lStartX !in 0 until bw || lStartY !in 0 until bh) return false
        val startIdx = lStartY * bw + lStartX

        val r0 = Color.red(seedPx); val g0 = Color.green(seedPx); val b0 = Color.blue(seedPx)
        val thr = threshold.coerceIn(8f, 80f)
        val thrSq = thr * thr
        val featherLimit = thr * 1.32f
        val featherSq = featherLimit * featherLimit
        val neighborLimit = (thr * 0.85f).coerceAtLeast(10f)
        val neighborSq = neighborLimit * neighborLimit
        val radSq = r * r

        val visited = BooleanArray(total)
        val queue = IntArray(total)
        var head = 0; var tail = 0
        visited[startIdx] = true
        queue[tail++] = startIdx

        var changed = false
        val dxs = intArrayOf(-1, 0, 1, -1, 1, -1, 0, 1)
        val dys = intArrayOf(-1, -1, -1, 0, 0, 1, 1, 1)

        while (head < tail) {
            val idx = queue[head++]
            val lx = idx % bw
            val ly = idx / bw
            val px = patch[idx]
            val a = Color.alpha(px)
            if (a < 6) continue

            val pr = Color.red(px); val pg = Color.green(px); val pb = Color.blue(px)
            val dr = pr - r0; val dg = pg - g0; val db = pb - b0
            val distSq = (dr * dr + dg * dg + db * db).toFloat()

            if (distSq <= thrSq) {
                patch[idx] = 0
                changed = true
                for (d in 0 until 8) {
                    val nx = lx + dxs[d]; val ny = ly + dys[d]
                    if (nx !in 0 until bw || ny !in 0 until bh) continue
                    val nIdx = ny * bw + nx
                    if (visited[nIdx]) continue
                    val wx = (minX + nx) - cx
                    val wy = (minY + ny) - cy
                    if (wx * wx + wy * wy > radSq) continue
                    // Edge-stop check against immediate neighbor so steep contours stay crisp
                    val nPx = patch[nIdx]
                    if (Color.alpha(nPx) < 6) continue
                    val ndr = Color.red(nPx) - pr
                    val ndg = Color.green(nPx) - pg
                    val ndb = Color.blue(nPx) - pb
                    if ((ndr * ndr + ndg * ndg + ndb * ndb).toFloat() <= neighborSq * 1.45f) {
                        visited[nIdx] = true
                        queue[tail++] = nIdx
                    } else {
                        // Gently soften immediate edge transition pixel without crossing boundary
                        val nDistSq = ((Color.red(nPx) - r0).let { it * it } +
                            (Color.green(nPx) - g0).let { it * it } +
                            (Color.blue(nPx) - b0).let { it * it }).toFloat()
                        if (nDistSq <= featherSq) {
                            visited[nIdx] = true
                            val t = ((sqrt(nDistSq) - thr) / (featherLimit - thr).coerceAtLeast(1f)).coerceIn(0f, 1f)
                            val newA = (Color.alpha(nPx) * t).roundToInt().coerceIn(0, Color.alpha(nPx))
                            patch[nIdx] = if (newA <= 5) 0 else Color.argb(newA, Color.red(nPx), Color.green(nPx), Color.blue(nPx))
                            changed = true
                        }
                    }
                }
            } else if (distSq <= featherSq) {
                val t = ((sqrt(distSq) - thr) / (featherLimit - thr).coerceAtLeast(1f)).coerceIn(0f, 1f)
                val newA = (a * t).roundToInt().coerceIn(0, a)
                patch[idx] = if (newA <= 5) 0 else Color.argb(newA, pr, pg, pb)
                changed = true
            }
        }

        if (changed) working.setPixels(patch, 0, bw, minX, minY, bw, bh)
        return changed
    }

    /** AI-free 8-way BFS Auto Color flood-fill from exact crosshair tap point. */
    fun autoColorFloodFillErase(
        working: Bitmap,
        startX: Int,
        startY: Int,
        threshold: Float
    ): Int {
        val w = working.width; val h = working.height
        if (startX !in 0 until w || startY !in 0 until h) return 0
        val total = w * h
        val pixels = IntArray(total)
        working.getPixels(pixels, 0, w, 0, 0, w, h)

        val seedIdx = startY * w + startX
        val seedPx = pixels[seedIdx]
        if (Color.alpha(seedPx) < 12) return 0

        val r0 = Color.red(seedPx); val g0 = Color.green(seedPx); val b0 = Color.blue(seedPx)
        val thr = threshold.coerceIn(5f, 90f)
        val thrSq = thr * thr
        val featherLimit = thr * 1.30f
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
            } else if (distSq <= featherSq) {
                val t = ((sqrt(distSq) - thr) / (featherLimit - thr).coerceAtLeast(1f)).coerceIn(0f, 1f)
                val softA = (a * t).roundToInt().coerceIn(0, a)
                pixels[idx] = if (softA <= 4) 0 else Color.argb(softA, Color.red(px), Color.green(px), Color.blue(px))
            }
        }

        if (erased > 0) working.setPixels(pixels, 0, w, 0, 0, w, h)
        return erased
    }

    /**
     * Non-destructive Step-2 Smooth Edge (0..5):
     * Always computes from untouched [baseSnapshot], never compounding erosion across taps.
     * Solid interior pixels are preserved 100%; only edge pixels receive anti-aliasing + halo cleanup.
     */
    fun smoothEdgeNonDestructive(baseSnapshot: Bitmap, level: Int): Bitmap {
        val clamped = level.coerceIn(0, 5)
        if (clamped == 0) {
            return baseSnapshot.copy(Bitmap.Config.ARGB_8888, false).apply { setHasAlpha(true) }
        }
        val w = baseSnapshot.width
        val h = baseSnapshot.height
        val total = w * h
        var cur = IntArray(total)
        baseSnapshot.getPixels(cur, 0, w, 0, 0, w, h)
        if (w <= 2 || h <= 2) {
            return Bitmap.createBitmap(cur, w, h, Bitmap.Config.ARGB_8888).apply { setHasAlpha(true) }
        }

        // Gentle passes scaled across 1..5
        val trimPasses = when (clamped) {
            1 -> 1
            2 -> 1
            3 -> 2
            4 -> 2
            else -> 3
        }
        val edgeRetention = when (clamped) {
            1 -> 0.72f
            2 -> 0.48f
            3 -> 0.42f
            4 -> 0.30f
            else -> 0.24f
        }
        val semiRetention = when (clamped) {
            1 -> 0.55f
            2 -> 0.35f
            3 -> 0.28f
            4 -> 0.20f
            else -> 0.14f
        }

        // 1) Contour-preserving trim + isolated spur removal + halo RGB decontamination
        repeat(trimPasses) {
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
                        val factor = if (a < 210) semiRetention else edgeRetention
                        val newA = (a * factor).roundToInt().coerceIn(0, 255)
                        if (newA <= 18) {
                            next[idx] = 0
                        } else {
                            // Decontaminate boundary RGB toward opaque interior neighbor
                            var rs = 0; var gs = 0; var bs = 0; var cnt = 0
                            for (n in intArrayOf(l, r, u, d)) {
                                if (Color.alpha(n) >= 215) {
                                    rs += Color.red(n); gs += Color.green(n); bs += Color.blue(n); cnt++
                                }
                            }
                            if (cnt > 0) {
                                val pull = if (clamped >= 3) 0.72f else 0.58f
                                val nr = (Color.red(px) * (1f - pull) + (rs / cnt) * pull).roundToInt().coerceIn(0, 255)
                                val ng = (Color.green(px) * (1f - pull) + (gs / cnt) * pull).roundToInt().coerceIn(0, 255)
                                val nb = (Color.blue(px) * (1f - pull) + (bs / cnt) * pull).roundToInt().coerceIn(0, 255)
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

        // 2) Subtle alpha feather anti-aliasing on boundary ring only so zoomed edges look velvety smooth
        val featherOut = cur.copyOf()
        val featherBlend = (0.28f + clamped * 0.08f).coerceAtMost(0.68f)
        for (y in 1 until h - 1) {
            val row = y * w
            for (x in 1 until w - 1) {
                val idx = row + x
                val px = cur[idx]
                val a = Color.alpha(px)
                if (a == 0) continue

                val al = Color.alpha(cur[idx - 1])
                val ar = Color.alpha(cur[idx + 1])
                val au = Color.alpha(cur[idx - w])
                val ad = Color.alpha(cur[idx + w])
                val hasEdge = al < 245 || ar < 245 || au < 245 || ad < 245
                if (!hasEdge) continue

                val avgA = (
                    a * 4 +
                        (al + ar + au + ad) * 2 +
                        Color.alpha(cur[idx - w - 1]) +
                        Color.alpha(cur[idx - w + 1]) +
                        Color.alpha(cur[idx + w - 1]) +
                        Color.alpha(cur[idx + w + 1])
                    ) / 16f
                val smoothed = (a * (1f - featherBlend) + avgA * featherBlend).roundToInt().coerceIn(0, 255)
                featherOut[idx] = if (smoothed <= 8) 0 else Color.argb(smoothed, Color.red(px), Color.green(px), Color.blue(px))
            }
        }

        return Bitmap.createBitmap(featherOut, w, h, Bitmap.Config.ARGB_8888).apply { setHasAlpha(true) }
    }

    /** Save cutout directly to Pictures/Eprint via MediaStore (PNG transparent or 96% JPG on color). */
    fun saveCutoutToGallery(ctx: Context, working: Bitmap, bgColorInt: Int?): String {
        val isPng = bgColorInt == null
        val displayName = if (isPng) "BG_Removed_Photo_${System.currentTimeMillis()}.png" else "BG_Removed_Photo_${System.currentTimeMillis()}.jpg"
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
            resolver.openOutputStream(uri)?.use { out ->
                if (isPng) {
                    working.compress(Bitmap.CompressFormat.PNG, 100, out)
                } else {
                    val flat = Bitmap.createBitmap(working.width, working.height, Bitmap.Config.ARGB_8888)
                    try {
                        val cv = Canvas(flat)
                        cv.drawColor(bgColorInt ?: Color.WHITE)
                        cv.drawBitmap(working, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                        flat.compress(Bitmap.CompressFormat.JPEG, 96, out)
                    } finally {
                        flat.recycle()
                    }
                }
            } ?: error("Could not open stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return if (isPng) "Saved transparent PNG to Pictures/Eprint" else "Saved HD JPG to Pictures/Eprint"
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }
}
