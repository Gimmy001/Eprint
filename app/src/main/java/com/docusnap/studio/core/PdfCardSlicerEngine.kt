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
        frontRegion = floatArrayOf(0.02f, 0.650f, 0.50f, 0.970f),
        backRegion = floatArrayOf(0.50f, 0.650f, 0.98f, 0.970f)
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

    @Volatile
    private var pdfBoxInitialized = false

    private fun ensurePdfBox(ctx: Context) {
        if (!pdfBoxInitialized) {
            synchronized(this) {
                if (!pdfBoxInitialized) {
                    PDFBoxResourceLoader.init(ctx.applicationContext)
                    pdfBoxInitialized = true
                }
            }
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
        val createdUnlocked = !password.isNullOrEmpty()
        val fileToRender = if (createdUnlocked) {
            ensurePdfBox(ctx)
            val unlocked = File(ctx.cacheDir, "slicer_unlocked_${System.nanoTime()}.pdf")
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

        val pfd = try {
            ParcelFileDescriptor.open(fileToRender, ParcelFileDescriptor.MODE_READ_ONLY)
        } catch (e: Exception) {
            if (createdUnlocked) fileToRender.delete()
            throw e
        }
        try {
            val renderer = try {
                PdfRenderer(pfd)
            } catch (_: SecurityException) {
                if (createdUnlocked) fileToRender.delete()
                throw PdfPasswordRequiredException()
            } catch (e: Exception) {
                if (createdUnlocked) fileToRender.delete()
                throw e
            }
            renderer.use { r ->
                val count = r.pageCount.coerceAtLeast(1)
                val safeIdx = pageIndex.coerceIn(0, count - 1)
                r.openPage(safeIdx).use { page ->
                    val maxDim = max(page.width, page.height).coerceAtLeast(1).toFloat()
                    val ratio = maxLongSidePx.toFloat() / maxDim
                    val tw = (page.width.coerceAtLeast(1) * ratio).roundToInt().coerceAtLeast(600)
                    val th = (page.height.coerceAtLeast(1) * ratio).roundToInt().coerceAtLeast(600)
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
                    val maxDim = max(page.width, page.height).coerceAtLeast(1).toFloat()
                    val ratio = maxLongSidePx.toFloat() / maxDim
                    val tw = (page.width.coerceAtLeast(1) * ratio).roundToInt().coerceAtLeast(600)
                    val th = (page.height.coerceAtLeast(1) * ratio).roundToInt().coerceAtLeast(600)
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
     * Structural & edge-aware auto-detector for e-Aadhaar, e-PAN & e-Voter A4 PDFs:
     * - AADHAAR: dedicated outer-frame + bottom border + horizontal dashed scissors-line detector (never clips header/footer/VID/QR).
     * - VOTER: solid dark outer vertical border detector first (fixes pale right edge on Back card) with density fallback.
     * - PAN: density edge detector with narrow center "Fold" text skip guard.
     */
    fun detectCardQuads(pageBmp: Bitmap, type: SlicerCardType): Pair<List<Offset>, List<Offset>> {
        if (type == SlicerCardType.AADHAAR) {
            return detectAadhaarQuads(pageBmp)
        }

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

        val activeThreshold = 0.28f

        // Collect contiguous active vertical segments separated by white gaps >= 4px
        val segments = mutableListOf<Pair<Int, Int>>()
        var segStart = -1
        var gapRun = 0
        val minGap = max(4, (h * 0.0045f).roundToInt())
        val minSegH = max(24, (h * 0.09f).roundToInt())

        for (ly in 0 until rh) {
            if (rowFill[ly] >= activeThreshold) {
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

        var bandTop: Int
        var bandBottom: Int
        if (bestBand != null) {
            bandTop = bestBand.first
            bandBottom = bestBand.second
            val bH = bandBottom - bandTop + 1
            if (bH > idealPairH * 1.18f) {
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
            val (ft, fb) = when (type) {
                SlicerCardType.PAN -> 0.770f to 0.950f
                SlicerCardType.VOTER -> 0.118f to 0.298f
                SlicerCardType.AADHAAR -> 0.706f to 0.946f
            }
            bandTop = ((ft * h).roundToInt() - ry0).coerceIn(0, rh - 10)
            bandBottom = ((fb * h).roundToInt() - ry0).coerceIn(bandTop + 10, rh - 1)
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

        // Horizontal edge refiner:
        // - For VOTER: first locate the crisp continuous solid dark outer vertical border lines
        //   (so even a pale/white right margin inside Back card is NEVER clipped!).
        // - For PAN (and VOTER fallback): use sustained interior fill check, skipping center dashed/"Fold" marks.
        fun refineHorizontalBounds(xStart: Int, xEnd: Int): Pair<Float, Float> {
            val subW = (xEnd - xStart).coerceAtLeast(1)
            val bH = (bandBottom - bandTop + 1).coerceAtLeast(1)
            val trimY = if (type == SlicerCardType.VOTER) (bH * 0.14f).roundToInt() else (bH * 0.08f).roundToInt()
            val y0 = (bandTop + trimY).coerceIn(bandTop, bandBottom)
            val y1 = (bandBottom - trimY).coerceIn(y0 + 4, bandBottom)

            val colFill = FloatArray(subW)
            val colDark = FloatArray(subW)
            val colSolidDark = FloatArray(subW)
            for (i in 0 until subW) {
                val lx = xStart + i
                var fillHits = 0
                var darkHits = 0
                var solidHits = 0
                var samples = 0
                var ly = y0
                while (ly <= y1) {
                    val px = pixels[ly * rw + lx]
                    val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
                    val lum = (r + g + b) / 3
                    val chroma = max(r, max(g, b)) - min(r, min(g, b))
                    if (lum < 245 || chroma > 8) fillHits++
                    if (lum < 190) darkHits++
                    if (lum < 175) solidHits++
                    samples++
                    ly += 2
                }
                colFill[i] = if (samples > 0) fillHits.toFloat() / samples else 0f
                colDark[i] = if (samples > 0) darkHits.toFloat() / samples else 0f
                colSolidDark[i] = if (samples > 0) solidHits.toFloat() / samples else 0f
            }

            // VOTER: Snap directly to the continuous solid outer rectangle border lines!
            // Dashed fold/cut lines only score ~0.35-0.52, while a real solid card frame scores >= 0.68.
            if (type == SlicerCardType.VOTER) {
                val edgeBand = (subW * 0.25f).roundToInt().coerceAtLeast(12)
                var solidLeft = -1
                for (i in 0 until min(edgeBand, subW)) {
                    if (colSolidDark[i] >= 0.68f) {
                        solidLeft = i
                        break
                    }
                }
                var solidRight = -1
                for (i in (subW - 1) downTo max(0, subW - edgeBand)) {
                    if (colSolidDark[i] >= 0.68f) {
                        solidRight = i
                        break
                    }
                }
                if (solidLeft != -1 && solidRight != -1 && solidRight - solidLeft >= subW * 0.65f) {
                    val padPx = max(1f, subW * 0.0025f)
                    return (rx0 + xStart + solidLeft - padPx).coerceAtLeast(0f) to
                        (rx0 + xStart + solidRight + padPx).coerceAtMost((w - 1).toFloat())
                }
            }

            // Lookahead window immediately INSIDE the candidate edge (~1.6% of page width, 6..24 px).
            val lookWin = max(6, min(24, (rw * 0.016f).roundToInt()))
            val minEdgeFill = 0.24f
            val minInteriorAvg = if (type == SlicerCardType.VOTER) 0.28f else 0.42f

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
                return (sum / cnt) >= minInteriorAvg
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

            // PAN: Skip narrow "Fold" text mark separated by a tiny white dip from the colored card edge
            if (type == SlicerCardType.PAN) {
                val maxSkip = min(22, (subW * 0.03f).roundToInt())
                var gapStart = -1
                for (i in (left + 1) until min(left + maxSkip, right - 40)) {
                    if (colFill[i] < 0.16f) {
                        gapStart = i
                        break
                    }
                }
                if (gapStart != -1) {
                    for (i in gapStart until min(left + maxSkip + 12, right - 40)) {
                        if (colFill[i] >= 0.35f) {
                            left = i
                            break
                        }
                    }
                }
                var rGapStart = -1
                for (i in (right - 1) downTo max(right - maxSkip, left + 40)) {
                    if (colFill[i] < 0.16f) {
                        rGapStart = i
                        break
                    }
                }
                if (rGapStart != -1) {
                    for (i in rGapStart downTo max(right - maxSkip - 12, left + 40)) {
                        if (colFill[i] >= 0.35f) {
                            right = i
                            break
                        }
                    }
                }
            }

            val padX = subW * 0.004f
            return (rx0 + xStart + left - padX).coerceAtLeast(0f) to
                (rx0 + xStart + right + padX).coerceAtMost((w - 1).toFloat())
        }

        val (fL, fR) = refineHorizontalBounds(0, (centerSplit - 2).coerceAtLeast(10))
        val (bL, bR) = refineHorizontalBounds((centerSplit + 2).coerceAtMost(rw - 10), rw)

        val padY = (bandBottom - bandTop) * 0.006f
        val yT = (ry0 + bandTop - padY).coerceIn(0f, (h - 1).toFloat())
        val yB = (ry0 + bandBottom + padY).coerceIn(yT + 20f, (h - 1).toFloat())

        val frontQuad = listOf(Offset(fL, yT), Offset(fR, yT), Offset(fR, yB), Offset(fL, yB))
        val backQuad = listOf(Offset(bL, yT), Offset(bR, yT), Offset(bR, yB), Offset(bL, yB))
        return frontQuad to backQuad
    }

    /**
     * Dedicated structural line detector for UIDAI e-Aadhaar PDFs.
     * Uses exact continuous PDF frame borders instead of QR fill density:
     * 1) Solid bottom horizontal border -> yB
     * 2) Solid outer left & right vertical borders -> fL, bR
     * 3) Pure monochrome dashed scissors cut-line (--- ✂ ---) with white space above & below -> yT
     * 4) Center vertical dashed line (and optional inner solid card borders) -> fR, bL
     */
    private fun detectAadhaarQuads(pageBmp: Bitmap): Pair<List<Offset>, List<Offset>> {
        val w = pageBmp.width
        val h = pageBmp.height
        val cardAspect = 85.6f / 53.98f

        val rx0 = (0.02f * w).roundToInt().coerceIn(0, w - 1)
        val rx1 = (0.98f * w).roundToInt().coerceIn(rx0 + 40, w - 1)
        val ry0 = (0.64f * h).roundToInt().coerceIn(0, h - 1)
        val ry1 = (0.98f * h).roundToInt().coerceIn(ry0 + 60, h - 1)
        val rw = rx1 - rx0 + 1
        val rh = ry1 - ry0 + 1
        val pixels = IntArray(rw * rh)
        pageBmp.getPixels(pixels, 0, rw, rx0, ry0, rw, rh)

        // 1) Bottom solid horizontal border (lowest continuous dark line with pure-white margin below)
        var bottomY = -1
        val scanBotMin = (rh * 0.50f).roundToInt()
        val hx0 = (rw * 0.10f).roundToInt()
        val hx1 = (rw * 0.90f).roundToInt()
        for (ly in (rh - 2) downTo scanBotMin) {
            val rowOff = ly * rw
            var darkCnt = 0
            var colorCnt = 0
            var samples = 0
            var lx = hx0
            while (lx < hx1) {
                val px = pixels[rowOff + lx]
                val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
                val lum = (r + g + b) / 3
                val chroma = max(r, max(g, b)) - min(r, min(g, b))
                if (lum < 195) darkCnt++
                if (chroma > 28) colorCnt++
                samples++
                lx += 3
            }
            val darkFrac = if (samples > 0) darkCnt.toFloat() / samples else 0f
            val colorFrac = if (samples > 0) colorCnt.toFloat() / samples else 0f
            if (darkFrac >= 0.52f && colorFrac < 0.08f) {
                bottomY = ly
                break
            }
        }
        if (bottomY == -1) {
            bottomY = ((0.946f * h).roundToInt() - ry0).coerceIn(rh / 2, rh - 2)
        }

        // 2) Outer solid vertical left & right frame borders across bottom card region
        val vy0 = max(0, bottomY - (h * 0.15f).roundToInt())
        val vy1 = max(vy0 + 10, bottomY - 4)

        fun colDarkFrac(lx: Int): Float {
            var dark = 0
            var samples = 0
            var ly = vy0
            while (ly <= vy1) {
                val px = pixels[ly * rw + lx]
                val lum = (Color.red(px) + Color.green(px) + Color.blue(px)) / 3
                if (lum < 190) dark++
                samples++
                ly += 2
            }
            return if (samples > 0) dark.toFloat() / samples else 0f
        }

        val outerLeftSearchMax = (rw * 0.25f).roundToInt()
        var outerLeft = -1
        for (lx in 0 until outerLeftSearchMax) {
            if (colDarkFrac(lx) >= 0.62f) {
                outerLeft = lx
                break
            }
        }
        if (outerLeft == -1) outerLeft = ((0.08f * w).roundToInt() - rx0).coerceIn(0, rw / 4)

        val outerRightSearchMin = (rw * 0.75f).roundToInt()
        var outerRight = -1
        for (lx in (rw - 1) downTo outerRightSearchMin) {
            if (colDarkFrac(lx) >= 0.62f) {
                outerRight = lx
                break
            }
        }
        if (outerRight == -1) outerRight = ((0.92f * w).roundToInt() - rx0).coerceIn(rw * 3 / 4, rw - 1)

        val pairW = (outerRight - outerLeft).coerceAtLeast(100)
        val singleCardW = pairW * 0.5f
        val idealCardH = singleCardW / cardAspect

        // 3) Pure monochrome horizontal dashed scissors cut-line (--- ✂ ---) ABOVE Bharat Sarkar / Ashoka emblem.
        // Rejects colored banners (orange/green) and dense text rows by checking low color + white gap above/below.
        val topSearchMin = max(4, bottomY - (idealCardH * 1.38f).roundToInt())
        val topSearchMax = max(topSearchMin + 10, bottomY - (idealCardH * 0.90f).roundToInt())
        val clX0 = (outerLeft + pairW * 0.04f).roundToInt().coerceIn(0, rw - 1)
        val clX1 = (outerRight - pairW * 0.04f).roundToInt().coerceIn(clX0 + 20, rw - 1)

        fun bandFillFrac(yStart: Int, yEnd: Int): Float {
            val ys = yStart.coerceIn(0, rh - 1)
            val ye = yEnd.coerceIn(ys, rh - 1)
            var hits = 0
            var samples = 0
            var ly = ys
            while (ly <= ye) {
                val off = ly * rw
                var lx = clX0
                while (lx < clX1) {
                    val px = pixels[off + lx]
                    val lum = (Color.red(px) + Color.green(px) + Color.blue(px)) / 3
                    if (lum < 225) hits++
                    samples++
                    lx += 4
                }
                ly += 2
            }
            return if (samples > 0) hits.toFloat() / samples else 1f
        }

        var topCutY = -1
        var bestCutScore = -1f
        for (ly in topSearchMax downTo topSearchMin) {
            val rowOff = ly * rw
            var transitions = 0
            var darkCnt = 0
            var colorCnt = 0
            var samples = 0
            var prevDark = false
            var lx = clX0
            while (lx < clX1) {
                val px = pixels[rowOff + lx]
                val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
                val lum = (r + g + b) / 3
                val chroma = max(r, max(g, b)) - min(r, min(g, b))
                val isDark = lum < 185
                if (isDark) darkCnt++
                if (chroma > 28) colorCnt++
                if (samples > 0 && isDark != prevDark) transitions++
                prevDark = isDark
                samples++
                lx += 2
            }
            val darkFrac = if (samples > 0) darkCnt.toFloat() / samples else 0f
            val colorFrac = if (samples > 0) colorCnt.toFloat() / samples else 0f
            if (colorFrac < 0.06f && transitions >= 20 && darkFrac in 0.10f..0.80f) {
                val above = bandFillFrac(ly - 10, ly - 4)
                val below = bandFillFrac(ly + 4, ly + 10)
                if (above < 0.22f && below < 0.28f) {
                    val expectedY = bottomY - idealCardH * 1.13f
                    val distPenalty = (kotlin.math.abs(ly - expectedY) / idealCardH).coerceAtMost(0.6f)
                    val score = transitions * (1.2f - above - below) * (1.1f - distPenalty * 0.4f)
                    if (score > bestCutScore) {
                        bestCutScore = score
                        topCutY = ly
                    }
                }
            }
        }
        if (topCutY == -1) {
            topCutY = (bottomY - (idealCardH * 1.13f).roundToInt()).coerceIn(0, bottomY - 40)
        }

        // 4) Center vertical dashed line (and snap cleanly to inner solid borders if present!)
        val midX0 = (outerLeft + pairW * 0.45f).roundToInt().coerceIn(0, rw - 1)
        val midX1 = (outerLeft + pairW * 0.55f).roundToInt().coerceIn(midX0 + 2, rw - 1)
        val midY0 = (topCutY + 14).coerceIn(0, rh - 1)
        val midY1 = (bottomY - 14).coerceIn(midY0 + 10, rh - 1)
        val idealMid = (outerLeft + outerRight) / 2

        var centerCutX = idealMid
        var bestMidScore = -1f
        for (lx in midX0..midX1) {
            var transitions = 0
            var darkCnt = 0
            var colorCnt = 0
            var samples = 0
            var prevDark = false
            var ly = midY0
            while (ly <= midY1) {
                val px = pixels[ly * rw + lx]
                val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
                val lum = (r + g + b) / 3
                val chroma = max(r, max(g, b)) - min(r, min(g, b))
                val isDark = lum < 190
                if (isDark) darkCnt++
                if (chroma > 28) colorCnt++
                if (samples > 0 && isDark != prevDark) transitions++
                prevDark = isDark
                samples++
                ly += 2
            }
            val darkFrac = if (samples > 0) darkCnt.toFloat() / samples else 0f
            val colorFrac = if (samples > 0) colorCnt.toFloat() / samples else 0f
            if (colorFrac < 0.06f && darkFrac in 0.08f..0.85f) {
                val centerBias = 1f - (kotlin.math.abs(lx - idealMid).toFloat() / (pairW * 0.1f)).coerceAtMost(0.8f)
                val score = transitions * 1.2f + darkFrac * 20f + centerBias * 10f
                if (score > bestMidScore) {
                    bestMidScore = score
                    centerCutX = lx
                }
            }
        }

        val innerSearchSpan = max(8, (pairW * 0.025f).roundToInt())
        fun innerSolidDark(lx: Int): Float {
            var dark = 0
            var samples = 0
            var ly = midY0
            while (ly <= midY1) {
                val px = pixels[ly * rw + lx]
                val lum = (Color.red(px) + Color.green(px) + Color.blue(px)) / 3
                if (lum < 185) dark++
                samples++
                ly += 3
            }
            return if (samples > 0) dark.toFloat() / samples else 0f
        }

        var frontRight = centerCutX - 2
        for (lx in (centerCutX - 3) downTo max(outerLeft + 40, centerCutX - innerSearchSpan)) {
            if (innerSolidDark(lx) >= 0.62f) {
                frontRight = lx + 1
                break
            }
        }
        var backLeft = centerCutX + 2
        for (lx in (centerCutX + 3)..min(outerRight - 40, centerCutX + innerSearchSpan)) {
            if (innerSolidDark(lx) >= 0.62f) {
                backLeft = lx - 1
                break
            }
        }

        val fL = (rx0 + outerLeft - 1f).coerceIn(0f, (w - 1).toFloat())
        val fR = (rx0 + frontRight).toFloat().coerceIn(fL + 40f, (w - 1).toFloat())
        val bL = (rx0 + backLeft).toFloat().coerceIn(0f, (w - 1).toFloat())
        val bR = (rx0 + outerRight + 1f).coerceIn(bL + 40f, (w - 1).toFloat())
        val yT = (ry0 + topCutY + 2f).coerceIn(0f, (h - 1).toFloat())
        val yB = (ry0 + bottomY + 2f).coerceIn(yT + 40f, (h - 1).toFloat())

        val frontQuad = listOf(Offset(fL, yT), Offset(fR, yT), Offset(fR, yB), Offset(fL, yB))
        val backQuad = listOf(Offset(bL, yT), Offset(bR, yT), Offset(bR, yB), Offset(bL, yB))
        return frontQuad to backQuad
    }

    /** Effective card DPI mapping — keeps 300/600/900/1200 chips intact without ever dropping 900/1200 below 600. */
    fun effectiveCardDpi(dpi: Int): Int = when {
        dpi <= 300 -> 300
        dpi <= 600 -> 600
        dpi <= 900 -> 650
        else -> 721
    }

    /**
     * Ultra-HD direct vector PDF card cropper!
     * Renders ONLY the selected card region directly from the PDF page via PdfRenderer + Matrix
     * at true effective DPI resolution (300 -> 1011px, 600 -> 2022px, 900 -> ~2190px, 1200 -> ~2430px max).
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

                    val effDpi = effectiveCardDpi(dpi)
                    val maxSide = 2450f
                    val desiredW = (3.37f * effDpi).coerceAtMost(maxSide)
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

    /** Ensure cropped card bitmap is sharp at the requested effective DPI (300/600/650/721 max). */
    fun prepareCardForDpi(warped: Bitmap, dpi: Int, largeFill: Boolean): Bitmap {
        val targetInW = if (largeFill) 3.85f else 3.37f // 85.6mm = 3.37in
        val targetInH = if (largeFill) 2.43f else 2.126f // 54mm = 2.126in
        val effDpi = effectiveCardDpi(dpi)
        val maxSide = if (largeFill) 2600f else 2450f
        val tw = (targetInW * effDpi).coerceAtMost(maxSide).roundToInt().coerceAtLeast(100)
        val th = (targetInH * effDpi).coerceAtMost(maxSide).roundToInt().coerceAtLeast(100)
        if (warped.width >= tw && warped.height >= th) return warped
        return Bitmap.createScaledBitmap(warped, tw, th, true)
    }

    /** Honest pixel readout for the selected DPI chip on card print sheet. */
    fun sheetPixelLabel(dpi: Int): String = when {
        dpi <= 300 -> "2480×3508 px"
        dpi <= 600 -> "4960×7016 px"
        dpi <= 900 -> "5373×7601 px • 650 eff."
        else -> "5952×8419 px • 721 max"
    }
}
