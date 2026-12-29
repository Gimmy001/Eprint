package com.docusnap.studio.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.ui.geometry.Offset
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class SlicerCardType(
    val id: String,
    val title: String,
    val printTitle: String,
    val description: String,
    val passwordHint: String,
    val defaultPageIndex: Int,
    // Search bounding boxes (normalized 0..1 on rendered PDF page) for auto-detecting Front & Back
    val frontRegion: FloatArray, // left, top, right, bottom
    val backRegion: FloatArray
) {
    AADHAAR(
        id = "eaadhaar_slicer",
        title = "e-Aadhaar Slicer",
        printTitle = "e-Aadhaar A4 Print",
        description = "Auto-snap bottom Front & Back cards from UIDAI e-Aadhaar PDF (unlocks password too).",
        passwordHint = "First 4 letters of Name (CAPS) + Birth Year (e.g. ANIL1995)",
        defaultPageIndex = 0,
        frontRegion = floatArrayOf(0.03f, 0.690f, 0.50f, 0.960f),
        backRegion = floatArrayOf(0.50f, 0.690f, 0.97f, 0.960f)
    ),
    PAN(
        id = "epan_slicer",
        title = "e-PAN Card Slicer",
        printTitle = "e-PAN A4 Print",
        description = "Auto-snap cut-out Front & Back PAN cards from NSDL / UTIITSL e-PAN PDF.",
        passwordHint = "Date of Birth in DDMMYYYY format (e.g. 15081995)",
        defaultPageIndex = 0,
        frontRegion = floatArrayOf(0.04f, 0.745f, 0.50f, 0.960f),
        backRegion = floatArrayOf(0.50f, 0.745f, 0.96f, 0.960f)
    ),
    VOTER(
        id = "evoter_slicer",
        title = "e-Voter Slicer",
        printTitle = "e-Voter A4 Print",
        description = "Auto-snap upper Front & Back EPIC cards from e-Voter PDF with crisp corners.",
        passwordHint = "Enter PDF password if this file is locked",
        defaultPageIndex = 0,
        frontRegion = floatArrayOf(0.03f, 0.085f, 0.50f, 0.345f),
        backRegion = floatArrayOf(0.50f, 0.085f, 0.97f, 0.345f)
    )
}

class PdfPasswordRequiredException : Exception("Password required")
class PdfWrongPasswordException : Exception("Incorrect password")

data class RenderedPdfPage(
    val bitmap: Bitmap,
    val pageCount: Int,
    val pageIndex: Int,
    val unlockedFile: File
)

object PdfCardSlicerEngine {

    private var pdfBoxInitialized = false

    private fun ensurePdfBox(ctx: Context) {
        if (!pdfBoxInitialized) {
            PDFBoxResourceLoader.init(ctx.applicationContext)
            pdfBoxInitialized = true
        }
    }

    /** Copy picked PDF Uri to a reusable temp file inside app cache. */
    fun copyUriToTempPdf(ctx: Context, uri: Uri, tag: String): File {
        val outFile = File(ctx.cacheDir, "slicer_src_${tag}.pdf")
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(outFile).use { output -> input.copyTo(output) }
        } ?: error("Could not read PDF file")
        return outFile
    }

    /**
     * Try opening [sourceFile] with Android PdfRenderer; if password-locked, decrypt using
     * PDFBox with [password] into a clean temp file and render at sharp high resolution.
     */
    fun openAndRenderPage(
        ctx: Context,
        sourceFile: File,
        pageIndex: Int,
        password: String? = null,
        maxLongSidePx: Int = 2800
    ): RenderedPdfPage {
        val fileToRender = if (!password.isNullOrEmpty()) {
            ensurePdfBox(ctx)
            val unlocked = File(ctx.cacheDir, "slicer_unlocked_${System.currentTimeMillis()}.pdf")
            try {
                PDDocument.load(sourceFile, password).use { doc ->
                    doc.isAllSecurityToBeRemoved = true
                    doc.save(unlocked)
                }
            } catch (_: InvalidPasswordException) {
                unlocked.delete()
                throw PdfWrongPasswordException()
            } catch (e: Exception) {
                unlocked.delete()
                throw e
            }
            unlocked
        } else {
            sourceFile
        }

        val pfd = ParcelFileDescriptor.open(fileToRender, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            val renderer = try {
                PdfRenderer(pfd)
            } catch (_: SecurityException) {
                throw PdfPasswordRequiredException()
            }
            renderer.use { r ->
                val count = r.pageCount.coerceAtLeast(1)
                val safeIdx = pageIndex.coerceIn(0, count - 1)
                r.openPage(safeIdx).use { page ->
                    val ratio = maxLongSidePx.toFloat() / max(page.width, page.height).toFloat()
                    val tw = (page.width * ratio).roundToInt().coerceAtLeast(600)
                    val th = (page.height * ratio).roundToInt().coerceAtLeast(600)
                    val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                    Canvas(bmp).drawColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    return RenderedPdfPage(bmp, count, safeIdx, fileToRender)
                }
            }
        } finally {
            pfd.close()
        }
    }

    /** Render another page directly from an already unlocked PDF file. */
    fun renderUnlockedPage(
        unlockedFile: File,
        pageIndex: Int,
        maxLongSidePx: Int = 2800
    ): RenderedPdfPage {
        val pfd = ParcelFileDescriptor.open(unlockedFile, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            PdfRenderer(pfd).use { r ->
                val count = r.pageCount.coerceAtLeast(1)
                val safeIdx = pageIndex.coerceIn(0, count - 1)
                r.openPage(safeIdx).use { page ->
                    val ratio = maxLongSidePx.toFloat() / max(page.width, page.height).toFloat()
                    val tw = (page.width * ratio).roundToInt().coerceAtLeast(600)
                    val th = (page.height * ratio).roundToInt().coerceAtLeast(600)
                    val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                    Canvas(bmp).drawColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    return RenderedPdfPage(bmp, count, safeIdx, unlockedFile)
                }
            }
        } finally {
            pfd.close()
        }
    }

    /**
     * 2-stage smart auto-detector for e-Aadhaar, e-PAN & e-Voter A4 PDFs:
     * 1) Finds the true solid card-pair vertical band [bandTop, bandBottom], ignoring thin header/instruction text lines.
     * 2) Splits Front & Back along the center vertical cut-gap and snaps tightly to each card's real printed edges.
     */
    fun detectCardQuads(pageBmp: Bitmap, type: SlicerCardType): Pair<List<Offset>, List<Offset>> {
        val w = pageBmp.width
        val h = pageBmp.height
        val cardAspect = 85.6f / 54.0f

        val rx0 = (min(type.frontRegion[0], type.backRegion[0]) * w).roundToInt().coerceIn(0, w - 1)
        val rx1 = (max(type.frontRegion[2], type.backRegion[2]) * w).roundToInt().coerceIn(rx0 + 40, w - 1)
        val ry0 = (min(type.frontRegion[1], type.backRegion[1]) * h).roundToInt().coerceIn(0, h - 1)
        val ry1 = (max(type.frontRegion[3], type.backRegion[3]) * h).roundToInt().coerceIn(ry0 + 40, h - 1)

        val rw = rx1 - rx0 + 1
        val rh = ry1 - ry0 + 1
        val pixels = IntArray(rw * rh)
        pageBmp.getPixels(pixels, 0, rw, rx0, ry0, rw, rh)

        val stepX = 3
        val stepY = 2
        val rowFill = FloatArray(rh)
        val rowDark = FloatArray(rh)

        // Compute per-row fill density (tinted card bg/photo/QR) & dark ink (borders/text)
        for (ly in 0 until rh step stepY) {
            val rowOff = ly * rw
            var fillHits = 0
            var darkHits = 0
            var samples = 0
            var lx = 0
            while (lx < rw) {
                val px = pixels[rowOff + lx]
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                val lum = (r + g + b) / 3
                val chroma = max(r, max(g, b)) - min(r, min(g, b))
                if (lum < 244 || chroma > 8) fillHits++
                if (lum < 180) darkHits++
                samples++
                lx += stepX
            }
            val den = if (samples > 0) fillHits.toFloat() / samples else 0f
            val dk = if (samples > 0) darkHits.toFloat() / samples else 0f
            rowFill[ly] = den
            if (ly + 1 < rh) rowFill[ly + 1] = den
            rowDark[ly] = dk
            if (ly + 1 < rh) rowDark[ly + 1] = dk
        }

        // For PAN & VOTER, cards have strong tinted fill separated by clear white gaps.
        // For AADHAAR, cards have solid bottom band + clear vertical side borders + dashed cut gap above.
        val isTintedCard = type == SlicerCardType.PAN || type == SlicerCardType.VOTER
        val activeThreshold = if (isTintedCard) 0.28f else 0.14f

        // Collect contiguous active vertical segments separated by white gaps >= 4px
        val segments = mutableListOf<Pair<Int, Int>>()
        var segStart = -1
        var gapRun = 0
        val minGap = max(4, (h * 0.0045f).roundToInt())
        val minSegH = max(24, (h * 0.09f).roundToInt())

        for (ly in 0 until rh) {
            val isActive = if (isTintedCard) rowFill[ly] >= activeThreshold else (rowFill[ly] >= activeThreshold || rowDark[ly] >= 0.08f)
            if (isActive) {
                if (segStart == -1) segStart = ly
                gapRun = 0
            } else if (segStart != -1) {
                gapRun++
                if (gapRun >= minGap) {
                    val segEnd = ly - gapRun
                    if (segEnd - segStart >= minSegH) {
                        segments.add(segStart to segEnd)
                    }
                    segStart = -1
                    gapRun = 0
                }
            }
        }
        if (segStart != -1 && (rh - 1) - segStart >= minSegH) {
            segments.add(segStart to (rh - 1))
        }

        // Pick the best segment matching a real CR-80 card pair height & high fill density
        val idealPairH = (rw * 0.44f) / cardAspect
        var bestBand: Pair<Int, Int>? = null
        var bestScore = -1f

        for ((s0, s1) in segments) {
            val sh = (s1 - s0 + 1).toFloat()
            var fillSum = 0f
            for (ly in s0..s1) fillSum += rowFill[ly]
            val avgFill = fillSum / sh
            val hRatio = sh / idealPairH.coerceAtLeast(1f)
            val heightScore = when {
                hRatio in 0.72f..1.25f -> 1.0f
                hRatio in 0.55f..1.45f -> 0.65f
                else -> 0.25f
            }
            val score = avgFill * 2.2f + heightScore
            if (score > bestScore) {
                bestScore = score
                bestBand = s0 to s1
            }
        }

        // If Aadhaar's thin scissor line bridged text & card, locate the sharp solid card top/bottom inside the band
        var bandTop: Int
        var bandBottom: Int
        if (bestBand != null) {
            bandTop = bestBand.first
            bandBottom = bestBand.second
            val bH = bandBottom - bandTop + 1
            if (bH > idealPairH * 1.18f) {
                // Trim weak instruction-text overhang from the top by sliding an ideal-height window
                val winH = idealPairH.roundToInt().coerceIn(minSegH, bH)
                var bestWinTop = bandTop
                var bestWinFill = -1f
                var curTop = bandTop
                while (curTop + winH <= bandBottom + 1) {
                    var sum = 0f
                    for (ly in curTop until (curTop + winH)) {
                        sum += rowFill[ly] * 2f + rowDark[ly]
                    }
                    if (sum > bestWinFill) {
                        bestWinFill = sum
                        bestWinTop = curTop
                    }
                    curTop += 3
                }
                bandTop = bestWinTop
                bandBottom = (bestWinTop + winH - 1).coerceAtMost(rh - 1)
            }
        } else {
            // Clean fallback to known official A4 template coordinates per card type
            val (ft, fb) = when (type) {
                SlicerCardType.AADHAAR -> 0.706f to 0.946f
                SlicerCardType.PAN -> 0.770f to 0.950f
                SlicerCardType.VOTER -> 0.118f to 0.298f
            }
            bandTop = ((ft * h).roundToInt() - ry0).coerceIn(0, rh - 10)
            bandBottom = ((fb * h).roundToInt() - ry0).coerceIn(bandTop + 10, rh - 1)
        }

        // e-Aadhaar SPECIFIC: Official UIDAI layout puts the white header band
        // (Ashok Stambh emblem + orange/green Bharat Sarkar + Aadhaar logo) ABOVE the tinted card body,
        // directly below the horizontal dashed scissors cut-line (--- ✂ ---).
        // Walk upward to include the full emblem/header strip and snap cleanly right below the cut line!
        if (type == SlicerCardType.AADHAAR) {
            val scanTopLimit = max(0, bandTop - (h * 0.085f).roundToInt())
            var detectedCutLineY = -1
            for (ly in bandTop downTo scanTopLimit) {
                val rowOff = ly * rw
                var transitions = 0
                var darkCnt = 0
                var samples = 0
                var prevDark = false
                val lxStart = (rw * 0.08f).roundToInt()
                val lxEnd = (rw * 0.92f).roundToInt()
                var lx = lxStart
                while (lx < lxEnd) {
                    val px = pixels[rowOff + lx]
                    val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
                    val lum = (r + g + b) / 3
                    val isDark = lum < 175
                    if (isDark) darkCnt++
                    if (samples > 0 && isDark != prevDark) transitions++
                    prevDark = isDark
                    samples++
                    lx += 2
                }
                val darkFrac = if (samples > 0) darkCnt.toFloat() / samples else 0f
                // A horizontal dashed scissor cut-line has many dark/white dashes across the page width
                if (transitions >= 18 && darkFrac in 0.06f..0.68f) {
                    detectedCutLineY = ly
                    // Keep checking slightly higher? No, first cut line directly above card body is exact.
                    // Ensure it's not a text row directly inside the card body (must be above header strip)
                    if (bandTop - ly >= (h * 0.012f).roundToInt()) break
                }
            }

            if (detectedCutLineY >= 0 && (bandTop - detectedCutLineY) in 4..(h * 0.082f).roundToInt()) {
                // Include a tiny 1-2px breathing room below the dashed line (no clipping of emblem!)
                bandTop = (detectedCutLineY + 2).coerceAtMost(bandTop)
            } else {
                // Fallback upward scan: pull in the sparse emblem + Bharat Sarkar orange/green header
                // until hitting a wide pure-white gap above the card header.
                var highestHeaderRow = bandTop
                var whiteRun = 0
                val maxWhiteGap = max(8, (h * 0.018f).roundToInt())
                for (ly in (bandTop - 1) downTo scanTopLimit) {
                    if (rowFill[ly] >= 0.018f || rowDark[ly] >= 0.008f) {
                        highestHeaderRow = ly
                        whiteRun = 0
                    } else {
                        whiteRun++
                        if (whiteRun >= maxWhiteGap) break
                    }
                }
                bandTop = highestHeaderRow
            }
        }

        // Strictly inside [bandTop, bandBottom], find center white cut-gap near x = 50%
        val midSearchL = (rw * 0.44f).roundToInt().coerceIn(0, rw - 1)
        val midSearchR = (rw * 0.56f).roundToInt().coerceIn(midSearchL + 1, rw - 1)
        var centerSplit = rw / 2
        var lowestMidFill = Float.MAX_VALUE
        for (lx in midSearchL..midSearchR step 2) {
            var hits = 0
            var samples = 0
            var ly = bandTop
            while (ly <= bandBottom) {
                val px = pixels[ly * rw + lx]
                val lum = (Color.red(px) + Color.green(px) + Color.blue(px)) / 3
                if (lum < 238) hits++
                samples++
                ly += 3
            }
            val ratio = if (samples > 0) hits.toFloat() / samples else 1f
            if (ratio < lowestMidFill) {
                lowestMidFill = ratio
                centerSplit = lx
            }
        }

        // Solid-card-edge horizontal refiner:
        // Skips isolated 1-3px vertical dashed cut/fold lines surrounded by white space!
        // That fixes e-Voter Back left edge (no center gap leak) AND tightens e-PAN margin cleanly.
        fun refineHorizontalBounds(xStart: Int, xEnd: Int): Pair<Float, Float> {
            val subW = (xEnd - xStart).coerceAtLeast(1)
            val bH = (bandBottom - bandTop + 1).coerceAtLeast(1)
            val trimY = if (type == SlicerCardType.AADHAAR) (bH * 0.22f).roundToInt() else (bH * 0.08f).roundToInt()
            val y0 = (bandTop + trimY).coerceIn(bandTop, bandBottom)
            val y1 = (bandBottom - trimY).coerceIn(y0 + 4, bandBottom)

            val colFill = FloatArray(subW)
            val colDark = FloatArray(subW)
            for (i in 0 until subW) {
                val lx = xStart + i
                var fillHits = 0
                var darkHits = 0
                var samples = 0
                var ly = y0
                while (ly <= y1) {
                    val px = pixels[ly * rw + lx]
                    val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
                    val lum = (r + g + b) / 3
                    val chroma = max(r, max(g, b)) - min(r, min(g, b))
                    if (lum < 245 || chroma > 8) fillHits++
                    if (lum < 190) darkHits++
                    samples++
                    ly += 2
                }
                colFill[i] = if (samples > 0) fillHits.toFloat() / samples else 0f
                colDark[i] = if (samples > 0) darkHits.toFloat() / samples else 0f
            }

            // Lookahead window immediately INSIDE the candidate edge (~1.6% of page width, 6..24 px).
            // A dashed fold/cut line has fill ~0.00-0.06 right after it; a real card has sustained body fill!
            val lookWin = max(6, min(24, (rw * 0.016f).roundToInt()))
            val minEdgeFill = if (isTintedCard) 0.24f else 0.16f
            val minInteriorAvg = if (isTintedCard) 0.42f else 0.20f

            fun isRealEdge(idx: Int, dir: Int): Boolean {
                if (colFill[idx] < minEdgeFill && colDark[idx] < 0.20f) return false
                var sum = 0f
                var cnt = 0
                var k = 2
                while (k <= lookWin) {
                    val j = idx + k * dir
                    if (j !in 0 until subW) break
                    sum += colFill[j]
                    cnt++
                    k++
                }
                if (cnt < 3) return false
                val interiorAvg = sum / cnt
                return interiorAvg >= minInteriorAvg
            }

            var left = -1
            for (i in 0 until subW) {
                if (isRealEdge(i, +1)) {
                    left = i
                    break
                }
            }

            var right = -1
            for (i in (subW - 1) downTo 0) {
                if (isRealEdge(i, -1)) {
                    right = i
                    break
                }
            }

            if (left == -1 || right == -1 || right - left < subW * 0.55f) {
                val inset = subW * 0.04f
                return (rx0 + xStart + inset) to (rx0 + xEnd - inset)
            }

            // Tighten neatly with tiny protective pad so borders are never clipped
            val padX = if (isTintedCard) subW * 0.004f else subW * 0.007f
            return (rx0 + xStart + left - padX).coerceAtLeast(0f) to
                (rx0 + xStart + right + padX).coerceAtMost((w - 1).toFloat())
        }

        val (fL, fR) = refineHorizontalBounds(0, (centerSplit - 2).coerceAtLeast(10))
        val (bL, bR) = refineHorizontalBounds((centerSplit + 2).coerceAtMost(rw - 10), rw)

        val padYTop = if (type == SlicerCardType.AADHAAR) (bandBottom - bandTop) * 0.008f else (bandBottom - bandTop) * 0.006f
        val padYBot = if (type == SlicerCardType.AADHAAR) (bandBottom - bandTop) * 0.010f else (bandBottom - bandTop) * 0.006f
        val yT = (ry0 + bandTop - padYTop).coerceIn(0f, (h - 1).toFloat())
        val yB = (ry0 + bandBottom + padYBot).coerceIn(yT + 20f, (h - 1).toFloat())

        val frontQuad = listOf(Offset(fL, yT), Offset(fR, yT), Offset(fR, yB), Offset(fL, yB))
        val backQuad = listOf(Offset(bL, yT), Offset(bR, yT), Offset(bR, yB), Offset(bL, yB))
        return frontQuad to backQuad
    }

    /**
     * Ultra-HD direct vector PDF card cropper!
     * Renders ONLY the selected card region directly from the PDF page via PdfRenderer + Matrix
     * at true [dpi] resolution (zero upscaling from the preview bitmap, razor-sharp text & QR codes).
     */
    fun sliceCardFromPdfVector(
        unlockedFile: File,
        pageIndex: Int,
        previewW: Int,
        previewH: Int,
        corners: List<Offset>,
        dpi: Int
    ): Bitmap? {
        if (corners.size != 4 || previewW <= 0 || previewH <= 0) return null
        val pfd = ParcelFileDescriptor.open(unlockedFile, ParcelFileDescriptor.MODE_READ_ONLY)
        try {
            PdfRenderer(pfd).use { r ->
                val safeIdx = pageIndex.coerceIn(0, (r.pageCount - 1).coerceAtLeast(0))
                r.openPage(safeIdx).use { page ->
                    val pw = page.width.toFloat()
                    val ph = page.height.toFloat()
                    val sx = pw / previewW.toFloat()
                    val sy = ph / previewH.toFloat()

                    val minX = (corners.minOf { it.x } * sx).coerceIn(0f, pw - 1f)
                    val maxX = (corners.maxOf { it.x } * sx).coerceIn(minX + 1f, pw)
                    val minY = (corners.minOf { it.y } * sy).coerceIn(0f, ph - 1f)
                    val maxY = (corners.maxOf { it.y } * sy).coerceIn(minY + 1f, ph)

                    val cropWpt = (maxX - minX).coerceAtLeast(1f)
                    val cropHpt = (maxY - minY).coerceAtLeast(1f)

                    // True CR-80 width = 85.6mm (3.37 in) -> target pixels at requested DPI (capped safely at 2400px)
                    val maxSide = 2400f
                    val desiredW = (3.37f * dpi).coerceAtMost(maxSide)
                    val desiredH = desiredW * (cropHpt / cropWpt)
                    val outW: Int
                    val outH: Int
                    if (desiredH > maxSide) {
                        outH = maxSide.roundToInt()
                        outW = (outH * (cropWpt / cropHpt)).roundToInt().coerceAtLeast(100)
                    } else {
                        outW = desiredW.roundToInt().coerceAtLeast(100)
                        outH = desiredH.roundToInt().coerceAtLeast(100)
                    }

                    val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
                    Canvas(bmp).drawColor(Color.WHITE)

                    val scaleX = outW / cropWpt
                    val scaleY = outH / cropHpt
                    val matrix = Matrix().apply {
                        postTranslate(-minX, -minY)
                        postScale(scaleX, scaleY)
                    }
                    page.render(bmp, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    return bmp
                }
            }
        } catch (_: Exception) {
            return null
        } finally {
            pfd.close()
        }
    }

    /** Ensure cropped card bitmap is sharp at the requested DPI (up to safe card ceiling). */
    fun prepareCardForDpi(warped: Bitmap, dpi: Int, largeFill: Boolean): Bitmap {
        val targetInW = if (largeFill) 3.85f else 3.37f // 85.6mm = 3.37in
        val targetInH = if (largeFill) 2.43f else 2.126f // 54mm = 2.126in
        val maxSide = 2400f
        val tw = (targetInW * dpi).coerceAtMost(maxSide).roundToInt().coerceAtLeast(100)
        val th = (targetInH * dpi).coerceAtMost(maxSide).roundToInt().coerceAtLeast(100)
        if (warped.width >= tw && warped.height >= th) return warped
        return Bitmap.createScaledBitmap(warped, tw, th, true)
    }

    /** Calculate clean pixel readout for the selected DPI chip on card print sheet. */
    fun sheetPixelLabel(dpi: Int): String = when (dpi) {
        300 -> "2480×3508 px"
        600 -> "4960×7016 px"
        900 -> "7440×10524 px"
        else -> "9920×14032 px"
    }
}
