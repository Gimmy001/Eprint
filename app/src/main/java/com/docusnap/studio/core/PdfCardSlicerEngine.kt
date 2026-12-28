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
        frontRegion = floatArrayOf(0.035f, 0.700f, 0.498f, 0.975f),
        backRegion = floatArrayOf(0.502f, 0.700f, 0.965f, 0.975f)
    ),
    PAN(
        id = "epan_slicer",
        title = "e-PAN Card Slicer",
        printTitle = "e-PAN A4 Print",
        description = "Auto-snap cut-out Front & Back PAN cards from NSDL / UTIITSL e-PAN PDF.",
        passwordHint = "Date of Birth in DDMMYYYY format (e.g. 15081995)",
        defaultPageIndex = 0,
        frontRegion = floatArrayOf(0.055f, 0.690f, 0.496f, 0.965f),
        backRegion = floatArrayOf(0.504f, 0.690f, 0.945f, 0.965f)
    ),
    VOTER(
        id = "evoter_slicer",
        title = "e-Voter Slicer",
        printTitle = "e-Voter A4 Print",
        description = "Auto-snap upper Front & Back EPIC cards from e-Voter PDF with crisp corners.",
        passwordHint = "Enter PDF password if this file is locked",
        defaultPageIndex = 0,
        frontRegion = floatArrayOf(0.035f, 0.055f, 0.495f, 0.390f),
        backRegion = floatArrayOf(0.505f, 0.055f, 0.965f, 0.390f)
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
     * Smart non-white contour auto-snap inside expected card regions for e-Aadhaar, e-PAN & e-Voter.
     * Detects printed card borders/headers/QR blocks instead of blind static boxes.
     */
    fun detectCardQuads(pageBmp: Bitmap, type: SlicerCardType): Pair<List<Offset>, List<Offset>> {
        val front = snapRegionToCard(pageBmp, type.frontRegion, type)
        val back = snapRegionToCard(pageBmp, type.backRegion, type)
        return front to back
    }

    private fun snapRegionToCard(pageBmp: Bitmap, reg: FloatArray, type: SlicerCardType): List<Offset> {
        val w = pageBmp.width
        val h = pageBmp.height
        val rx0 = (reg[0] * w).roundToInt().coerceIn(0, w - 1)
        val ry0 = (reg[1] * h).roundToInt().coerceIn(0, h - 1)
        val rx1 = (reg[2] * w).roundToInt().coerceIn(rx0 + 10, w - 1)
        val ry1 = (reg[3] * h).roundToInt().coerceIn(ry0 + 10, h - 1)

        val rw = rx1 - rx0 + 1
        val rh = ry1 - ry0 + 1
        val rowCount = IntArray(rh)
        val colCount = IntArray(rw)
        val pixels = IntArray(rw * rh)
        pageBmp.getPixels(pixels, 0, rw, rx0, ry0, rw, rh)

        val step = 2
        for (ly in 0 until rh step step) {
            val rowOff = ly * rw
            for (lx in 0 until rw step step) {
                val px = pixels[rowOff + lx]
                val r = Color.red(px)
                val g = Color.green(px)
                val b = Color.blue(px)
                // Any non-pure-white printed ink, dashed border, photo, saffron/green band or blue tint
                if (r < 242 || g < 242 || b < 242) {
                    rowCount[ly]++
                    colCount[lx]++
                }
            }
        }

        val minRowHits = max(3, (rw / step) / 60)
        val minColHits = max(3, (rh / step) / 60)

        var top = -1; var bottom = -1; var left = -1; var right = -1
        for (ly in 0 until rh step step) {
            if (rowCount[ly] >= minRowHits) {
                if (top == -1) top = ly
                bottom = ly
            }
        }
        for (lx in 0 until rw step step) {
            if (colCount[lx] >= minColHits) {
                if (left == -1) left = lx
                right = lx
            }
        }

        // Fallback gracefully to clean CR-80 proportioned region if image is blank/very faint
        val cardAspect = 85.6f / 54.0f
        if (left == -1 || right - left < rw * 0.45f || bottom - top < rh * 0.35f) {
            val boxW = rw * 0.90f
            val boxH = (boxW / cardAspect).coerceAtMost(rh * 0.90f)
            val adjW = boxH * cardAspect
            val cx = (rx0 + rx1) * 0.5f
            val cy = (ry0 + ry1) * 0.5f
            return listOf(
                Offset(cx - adjW * 0.5f, cy - boxH * 0.5f),
                Offset(cx + adjW * 0.5f, cy - boxH * 0.5f),
                Offset(cx + adjW * 0.5f, cy + boxH * 0.5f),
                Offset(cx - adjW * 0.5f, cy + boxH * 0.5f)
            )
        }

        // Tiny clean outer margin so rounded/C-corners and outer hairline borders stay intact
        val padX = when (type) {
            SlicerCardType.VOTER -> rw * 0.012f
            else -> rw * 0.010f
        }
        val padY = rh * 0.014f

        val l = (rx0 + left - padX).coerceIn(0f, (w - 1).toFloat())
        val t = (ry0 + top - padY).coerceIn(0f, (h - 1).toFloat())
        val r = (rx0 + right + padX).coerceIn(l + 20f, (w - 1).toFloat())
        val b = (ry0 + bottom + padY).coerceIn(t + 20f, (h - 1).toFloat())

        // Enforce gentle CR-80 card height if detected ink stops just above the bottom white padding
        val detW = r - l
        val detH = b - t
        val idealH = detW / cardAspect
        val finalT: Float
        val finalB: Float
        if (detH < idealH * 0.88f && idealH <= rh * 1.06f) {
            val expand = (idealH - detH) * 0.5f
            finalT = (t - expand).coerceIn(0f, (h - 1).toFloat())
            finalB = (b + expand).coerceIn(finalT + 20f, (h - 1).toFloat())
        } else {
            finalT = t
            finalB = b
        }

        return listOf(
            Offset(l, finalT),
            Offset(r, finalT),
            Offset(r, finalB),
            Offset(l, finalB)
        )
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
