package com.docusnap.studio.core

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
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
        frontRegion = floatArrayOf(0.03f, 0.715f, 0.50f, 0.960f),
        backRegion = floatArrayOf(0.50f, 0.715f, 0.97f, 0.960f)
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
                SlicerCardType.AADHAAR -> 0.728f to 0.946f
                SlicerCardType.PAN -> 0.770f to 0.950f
                SlicerCardType.VOTER -> 0.118f to 0.298f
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

        fun refineHorizontalBounds(xStart: Int, xEnd: Int): Pair<Float, Float> {
            val subW = (xEnd - xStart).coerceAtLeast(1)
            val bH = (bandBottom - bandTop + 1).coerceAtLeast(1)
            val minColHits = max(4, (bH / 3) / 14)
            var left = -1
            var right = -1
            for (lx in xStart until xEnd step 2) {
                var hits = 0
                var ly = bandTop
                while (ly <= bandBottom) {
                    val px = pixels[ly * rw + lx]
                    val r = Color.red(px); val g = Color.green(px); val b = Color.blue(px)
                    val lum = (r + g + b) / 3
                    val chroma = max(r, max(g, b)) - min(r, min(g, b))
                    if (lum < 242 || chroma > 8) hits++
                    ly += 3
                }
                if (hits >= minColHits) {
                    if (left == -1) left = lx
                    right = lx
                }
            }
            if (left == -1 || right - left < subW * 0.55f) {
                val inset = subW * 0.04f
                return (rx0 + xStart + inset) to (rx0 + xEnd - inset)
            }
            val padX = subW * 0.008f
            return (rx0 + left - padX).coerceAtLeast(0f) to (rx0 + right + padX).coerceAtMost((w - 1).toFloat())
        }

        val (fL, fR) = refineHorizontalBounds(0, (centerSplit - 2).coerceAtLeast(10))
        val (bL, bR) = refineHorizontalBounds((centerSplit + 2).coerceAtMost(rw - 10), rw)

        val padY = (bandBottom - bandTop) * 0.015f
        val yT = (ry0 + bandTop - padY).coerceIn(0f, (h - 1).toFloat())
        val yB = (ry0 + bandBottom + padY).coerceIn(yT + 20f, (h - 1).toFloat())

        val frontQuad = listOf(Offset(fL, yT), Offset(fR, yT), Offset(fR, yB), Offset(fL, yB))
        val backQuad = listOf(Offset(bL, yT), Offset(bR, yT), Offset(bR, yB), Offset(bL, yB))
        return frontQuad to backQuad
    }

    /** Ensure cropped card bitmap is sharp at the requested DPI (up to safe card ceiling). */
    fun prepareCardForDpi(warped: Bitmap, dpi: Int, largeFill: Boolean): Bitmap {
        val targetInW = if (largeFill) 3.85f else 3.37f // 85.6mm = 3.37in
        val targetInH = if (largeFill) 2.43f else 2.126f // 54mm = 2.126in
        val maxSide = 2200f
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
