package com.docusnap.studio.core

import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.*
import android.print.*
import android.provider.MediaStore
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import java.io.FileOutputStream
import java.io.OutputStream

const val A4W = 2480
const val A4H = 3508
private const val EXACT_CARD_W = 1011f // 85.6 mm at 300 DPI
private const val EXACT_CARD_H = 638f  // 54 mm at 300 DPI
private const val CR80_CORNER_RADIUS_300DPI = 37.6f // ISO/IEC 7810 ID-1 standard 3.18 mm at 300 DPI

/** One renderer for preview, JPG, PDF and print, so all four match. */
fun drawSheet(
    cv: Canvas,
    cards: List<Bitmap?>,
    copies: Int,
    cut: Boolean,
    largeFill: Boolean = false,
    roundCorners: Boolean = false
) {
    val image = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.GRAY
        pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }
    cv.drawRect(0f, 0f, A4W.toFloat(), A4H.toFloat(), Paint().apply { color = Color.WHITE })

    val cardW: Float
    val cardH: Float
    val gapX: Float
    val startX: Float
    val startY: Float
    val gapY: Float

    if (largeFill) {
        // Larger photocopy-style fill with tight balanced margins (~5mm sides, ~7mm top)
        cardW = 1155f
        cardH = 729f
        gapX = 50f
        startX = (A4W - (cardW * 2f + gapX)) / 2f
        startY = 82f
        gapY = 74f
    } else {
        // Exact CR-80 ID card size (85.6 x 54 mm) centered with neat top margin (~10mm)
        cardW = EXACT_CARD_W
        cardH = EXACT_CARD_H
        gapX = 60f
        startX = (A4W - (cardW * 2f + gapX)) / 2f
        startY = 118f
        gapY = 88f
    }

    val cornerR = if (roundCorners) CR80_CORNER_RADIUS_300DPI * (cardW / EXACT_CARD_W) else 0f

    repeat(copies) { row ->
        val y = startY + row * (cardH + gapY)
        cards.forEachIndexed { col, b ->
            if (b != null) {
                val x = startX + col * (cardW + gapX)
                val r = RectF(x, y, x + cardW, y + cardH)
                if (roundCorners && cornerR > 0f) {
                    val clip = Path().apply { addRoundRect(r, cornerR, cornerR, Path.Direction.CW) }
                    cv.save()
                    cv.clipPath(clip)
                    cv.drawBitmap(b, null, r, image)
                    cv.restore()
                    if (cut) cv.drawRoundRect(r, cornerR, cornerR, line)
                } else {
                    cv.drawBitmap(b, null, r, image)
                    if (cut) cv.drawRect(r, line)
                }
            }
        }
    }
}

fun writePdf(
    out: OutputStream,
    cards: List<Bitmap?>,
    copies: Int,
    cut: Boolean,
    largeFill: Boolean = false,
    roundCorners: Boolean = false
) {
    val doc = PdfDocument()
    try {
        val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
        page.canvas.scale(595f / A4W, 842f / A4H)
        drawSheet(page.canvas, cards, copies, cut, largeFill, roundCorners)
        doc.finishPage(page)
        doc.writeTo(out)
    } finally { doc.close() }
}

fun writePdfLossless(
    ctx: Context,
    out: OutputStream,
    cards: List<Bitmap?>,
    copies: Int,
    cut: Boolean,
    largeFill: Boolean = false,
    roundCorners: Boolean = false
) {
    PDFBoxResourceLoader.init(ctx.applicationContext)
    val b = Bitmap.createBitmap(A4W, A4H, Bitmap.Config.ARGB_8888)
    try {
        drawSheet(Canvas(b), cards, copies, cut, largeFill, roundCorners)
        PDDocument().use { doc ->
            val page = PDPage(PDRectangle(595.28f, 841.89f))
            doc.addPage(page)
            val pdImg = LosslessFactory.createFromImage(doc, b)
            PDPageContentStream(doc, page).use { cs ->
                cs.drawImage(pdImg, 0f, 0f, 595.28f, 841.89f)
            }
            doc.save(out)
        }
    } finally {
        b.recycle()
    }
}

private fun injectSheetJpegDpi(jpeg: ByteArray, dpi: Int): ByteArray {
    val safeDpi = dpi.coerceIn(72, 2400)
    val hi = ((safeDpi shr 8) and 0xFF).toByte()
    val lo = (safeDpi and 0xFF).toByte()
    if (jpeg.size >= 20 &&
        jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte() &&
        jpeg[2] == 0xFF.toByte() && jpeg[3] == 0xE0.toByte() &&
        jpeg[6] == 'J'.code.toByte() && jpeg[7] == 'F'.code.toByte() &&
        jpeg[8] == 'I'.code.toByte() && jpeg[9] == 'F'.code.toByte()
    ) {
        val out = jpeg.copyOf()
        out[13] = 1
        out[14] = hi; out[15] = lo
        out[16] = hi; out[17] = lo
        return out
    }
    if (jpeg.size >= 2 && jpeg[0] == 0xFF.toByte() && jpeg[1] == 0xD8.toByte()) {
        val app0 = byteArrayOf(
            0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10,
            'J'.code.toByte(), 'F'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 0x00,
            0x01, 0x01, 0x01, hi, lo, hi, lo, 0x00, 0x00
        )
        return byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + app0 + jpeg.copyOfRange(2, jpeg.size)
    }
    return jpeg
}

fun writeJpg(
    out: OutputStream,
    cards: List<Bitmap?>,
    copies: Int,
    cut: Boolean,
    largeFill: Boolean = false,
    dpi: Int = 300,
    roundCorners: Boolean = false
) {
    val effDpi = PdfCardSlicerEngine.effectiveCardDpi(dpi)
    val tryDpis = listOf(effDpi, 650, 600, 300).distinct().filter { it <= effDpi }
    for (d in tryDpis) {
        val cw = ((A4W / 300f) * d).toInt().coerceAtLeast(100)
        val ch = ((A4H / 300f) * d).toInt().coerceAtLeast(100)
        if (cw.toLong() * ch.toLong() > 52_000_000L && d > 600) continue
        try {
            val b = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
            val cv = Canvas(b)
            cv.scale(cw.toFloat() / A4W, ch.toFloat() / A4H)
            drawSheet(cv, cards, copies, cut, largeFill, roundCorners)
            val baos = java.io.ByteArrayOutputStream()
            b.compress(Bitmap.CompressFormat.JPEG, 100, baos)
            b.recycle()
            out.write(injectSheetJpegDpi(baos.toByteArray(), d))
            return
        } catch (_: OutOfMemoryError) {
            System.gc()
        }
    }
    val b = Bitmap.createBitmap(A4W, A4H, Bitmap.Config.ARGB_8888)
    try {
        drawSheet(Canvas(b), cards, copies, cut, largeFill, roundCorners)
        val baos = java.io.ByteArrayOutputStream()
        b.compress(Bitmap.CompressFormat.JPEG, 100, baos)
        out.write(injectSheetJpegDpi(baos.toByteArray(), 300))
    } finally {
        b.recycle()
    }
}

fun save(ctx: Context, pdf: Boolean, write: (OutputStream) -> Unit): Uri {
    val collection = if (pdf) MediaStore.Downloads.EXTERNAL_CONTENT_URI
    else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "ID_Card_A4_${System.currentTimeMillis()}" + if (pdf) ".pdf" else ".jpg")
        put(MediaStore.MediaColumns.MIME_TYPE, if (pdf) "application/pdf" else "image/jpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, (if (pdf) "Download" else "Pictures") + "/Eprint")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val resolver = ctx.contentResolver
    val uri = resolver.insert(collection, values) ?: error("Could not create file")
    try {
        resolver.openOutputStream(uri)?.use(write) ?: error("Could not open stream")
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
}

/** Sends a true A4 PDF to the system print dialog, with no fit-to-page shrinking. */
fun printPdf(ctx: Context, dpi: Int = 300, write: (OutputStream) -> Unit) {
    val adapter = object : PrintDocumentAdapter() {
        override fun onLayout(old: PrintAttributes?, new: PrintAttributes, signal: CancellationSignal?, cb: LayoutResultCallback, extras: Bundle?) {
            cb.onLayoutFinished(PrintDocumentInfo.Builder("Eprint.pdf").setPageCount(1).build(), true)
        }
        override fun onWrite(pages: Array<out PageRange>, dest: ParcelFileDescriptor, signal: CancellationSignal?, cb: WriteResultCallback) {
            try {
                FileOutputStream(dest.fileDescriptor).use(write)
                cb.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
            } catch (e: Exception) { cb.onWriteFailed(e.message) }
        }
    }
    val attrs = PrintAttributes.Builder()
        .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
        .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
        .setResolution(PrintAttributes.Resolution("eprint", "Eprint $dpi DPI", dpi, dpi))
        .build()
    ctx.getSystemService(PrintManager::class.java).print("Eprint", adapter, attrs)
}
