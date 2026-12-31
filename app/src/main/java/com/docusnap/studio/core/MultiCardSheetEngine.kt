package com.docusnap.studio.core

import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.provider.MediaStore
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import kotlin.math.roundToInt

const val MAX_MULTI_DOCS = 4
const val MAX_MULTI_SHEETS = 5

data class MultiDocRow(
    val id: Long,
    val label: String,
    val front: Bitmap?,
    val back: Bitmap?,
    val x: Float, // Left edge of the Front+Back pair in A4 px (0..A4W)
    val y: Float  // Top edge of the Front+Back pair in A4 px (0..A4H)
)

data class MultiCardGeom(
    val cardW: Float,
    val cardH: Float,
    val gapX: Float,
    val pairW: Float,
    val centerX: Float,
    val rowSlotYs: List<Float>,
    val cornerRadius: Float
)

object MultiCardSheetEngine {

    private const val EXACT_CARD_W = 1011f // 85.6 mm @ 300 DPI
    private const val EXACT_CARD_H = 638f  // 54.0 mm @ 300 DPI
    private const val CR80_RADIUS = 37.6f  // 3.18 mm @ 300 DPI

    val dpiOptions = listOf(300, 600, 900, 1200)

    /**
     * Real-world A4 geometry (2480 x 3508 px @ 300 DPI) cleanly dividing up to
     * 4 Front+Back document pairs vertically with safe printer margins.
     */
    fun geometry(largeFill: Boolean): MultiCardGeom {
        val cardW: Float
        val cardH: Float
        val gapX: Float
        val startY: Float
        val gapY: Float

        if (largeFill) {
            // Larger photocopy-style fill: max 4 pairs fit neatly with ~10mm top/bottom margin
            cardW = 1155f
            cardH = 729f
            gapX = 50f
            startY = 118f
            gapY = 118f
        } else {
            // Exact CR-80 ID card (85.6 x 54 mm): 4 pairs balanced symmetrically with ~15mm top/bottom margin
            cardW = EXACT_CARD_W
            cardH = EXACT_CARD_H
            gapX = 60f
            startY = 176f
            gapY = 200f
        }

        val pairW = cardW * 2f + gapX
        val centerX = (A4W - pairW) / 2f
        val slots = (0 until MAX_MULTI_DOCS).map { i -> startY + i * (cardH + gapY) }
        val radius = CR80_RADIUS * (cardW / EXACT_CARD_W)
        return MultiCardGeom(cardW, cardH, gapX, pairW, centerX, slots, radius)
    }

    /** Re-align all document rows cleanly down the A4 sheet with equal balanced spacing. */
    fun autoAlignRows(rows: List<MultiDocRow>, largeFill: Boolean): List<MultiDocRow> {
        val g = geometry(largeFill)
        if (rows.isEmpty()) return rows
        return rows.mapIndexed { idx, row ->
            val slotY = g.rowSlotYs.getOrElse(idx) { g.rowSlotYs.last() }
            row.copy(x = g.centerX, y = slotY)
        }
    }

    /** Clamp a dragged row strictly within the A4 sheet boundaries. */
    fun clampRow(row: MultiDocRow, newX: Float, newY: Float, largeFill: Boolean): Pair<Float, Float> {
        val g = geometry(largeFill)
        val hasBack = row.back != null
        val activeW = if (hasBack) g.pairW else g.cardW
        val maxX = (A4W - activeW).coerceAtLeast(0f)
        val maxY = (A4H - g.cardH).coerceAtLeast(0f)
        return newX.coerceIn(0f, maxX) to newY.coerceIn(0f, maxY)
    }

    /**
     * Draw the clean print/export A4 sheet (NO invisible/magnetic guide lines ever printed!).
     * Single source of truth for JPG, PDF, and Android PrintManager.
     */
    fun drawSheet(
        cv: Canvas,
        rows: List<MultiDocRow>,
        cutLines: Boolean,
        roundCorners: Boolean,
        largeFill: Boolean
    ) {
        val g = geometry(largeFill)
        cv.drawRect(0f, 0f, A4W.toFloat(), A4H.toFloat(), Paint().apply { color = Color.WHITE })

        val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val cutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.GRAY
            pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
        }
        val radius = if (roundCorners) g.cornerRadius else 0f

        fun drawCard(bmp: Bitmap, left: Float, top: Float) {
            val r = RectF(left, top, left + g.cardW, top + g.cardH)
            if (roundCorners && radius > 0f) {
                val path = Path().apply { addRoundRect(r, radius, radius, Path.Direction.CW) }
                cv.save()
                cv.clipPath(path)
                cv.drawBitmap(bmp, null, r, imgPaint)
                cv.restore()
                if (cutLines) cv.drawRoundRect(r, radius, radius, cutPaint)
            } else {
                cv.drawBitmap(bmp, null, r, imgPaint)
                if (cutLines) cv.drawRect(r, cutPaint)
            }
        }

        for (row in rows) {
            row.front?.let { drawCard(it, row.x, row.y) }
            row.back?.let { drawCard(it, row.x + g.cardW + g.gapX, row.y) }
        }
    }

    private fun injectJpegDpi(jpeg: ByteArray, dpi: Int): ByteArray {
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

    private fun writePagesLosslessPdf(
        ctx: Context,
        out: java.io.OutputStream,
        pages: List<List<MultiDocRow>>,
        cutLines: Boolean,
        roundCorners: Boolean,
        largeFill: Boolean
    ) {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        PDDocument().use { doc ->
            pages.forEach { sheetRows ->
                val bmp = Bitmap.createBitmap(A4W, A4H, Bitmap.Config.ARGB_8888)
                try {
                    drawSheet(Canvas(bmp), sheetRows, cutLines, roundCorners, largeFill)
                    val page = PDPage(PDRectangle(595.28f, 841.89f))
                    doc.addPage(page)
                    val pdImg = LosslessFactory.createFromImage(doc, bmp)
                    PDPageContentStream(doc, page).use { cs ->
                        cs.drawImage(pdImg, 0f, 0f, 595.28f, 841.89f)
                    }
                } finally {
                    bmp.recycle()
                }
            }
            doc.save(out)
        }
    }

    fun saveJpg(
        ctx: Context,
        rows: List<MultiDocRow>,
        cutLines: Boolean,
        roundCorners: Boolean,
        largeFill: Boolean,
        requestedDpi: Int
    ): Uri {
        val effDpi = PdfCardSlicerEngine.effectiveCardDpi(requestedDpi)
        val scale = (effDpi / 300f).coerceIn(1f, 2f)
        val outW = (A4W * scale).roundToInt()
        val outH = (A4H * scale).roundToInt()
        var actualDpi = (300f * scale).roundToInt()
        val bmp = try {
            Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        } catch (_: OutOfMemoryError) {
            actualDpi = 300
            Bitmap.createBitmap(A4W, A4H, Bitmap.Config.ARGB_8888)
        }
        val baos = ByteArrayOutputStream()
        try {
            val cv = Canvas(bmp)
            cv.scale(bmp.width / A4W.toFloat(), bmp.height / A4H.toFloat())
            drawSheet(cv, rows, cutLines, roundCorners, largeFill)
            bmp.compress(Bitmap.CompressFormat.JPEG, 100, baos)
        } finally {
            bmp.recycle()
        }
        val tagged = injectJpegDpi(baos.toByteArray(), actualDpi)

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "Multi_Card_A4_${actualDpi}dpi_${System.currentTimeMillis()}.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Eprint")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Could not create image")
        try {
            resolver.openOutputStream(uri)?.use { it.write(tagged) } ?: error("Could not open stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    fun savePdf(
        ctx: Context,
        rows: List<MultiDocRow>,
        cutLines: Boolean,
        roundCorners: Boolean,
        largeFill: Boolean
    ): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "Multi_Card_A4_${System.currentTimeMillis()}.pdf")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Eprint")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Could not create PDF")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                writePagesLosslessPdf(ctx, out, listOf(rows), cutLines, roundCorners, largeFill)
            } ?: error("Could not open stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    fun printSheet(
        ctx: Context,
        rows: List<MultiDocRow>,
        cutLines: Boolean,
        roundCorners: Boolean,
        largeFill: Boolean
    ) {
        val pm = ctx.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val attr = PrintAttributes.Builder()
            .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()
        pm.print("Multi_Card_A4", object : PrintDocumentAdapter() {
            override fun onLayout(
                old: PrintAttributes?,
                new: PrintAttributes,
                sig: CancellationSignal,
                cb: LayoutResultCallback,
                extras: Bundle?
            ) {
                cb.onLayoutFinished(
                    PrintDocumentInfo.Builder("Multi_Card_A4.pdf")
                        .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                        .setPageCount(1)
                        .build(),
                    true
                )
            }

            override fun onWrite(
                pages: Array<PageRange>,
                dest: ParcelFileDescriptor,
                sig: CancellationSignal,
                cb: WriteResultCallback
            ) {
                try {
                    val doc = PdfDocument()
                    try {
                        val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
                        page.canvas.scale(595f / A4W, 842f / A4H)
                        drawSheet(page.canvas, rows, cutLines, roundCorners, largeFill)
                        doc.finishPage(page)
                        FileOutputStream(dest.fileDescriptor).use { doc.writeTo(it) }
                    } finally {
                        doc.close()
                    }
                    cb.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: Exception) {
                    cb.onWriteFailed(e.message)
                }
            }
        }, attr)
    }

    /** Export every non-empty A4 sheet as its own crisp JPG in Pictures/Eprint. Returns first/last Uri for quick preview. */
    fun saveMultiPageJpg(
        ctx: Context,
        pages: List<List<MultiDocRow>>,
        cutLines: Boolean,
        roundCorners: Boolean,
        largeFill: Boolean,
        requestedDpi: Int
    ): Uri? {
        val nonEmpty = pages.filter { it.isNotEmpty() }
        if (nonEmpty.isEmpty()) return null
        val effDpi = PdfCardSlicerEngine.effectiveCardDpi(requestedDpi)
        val scale = (effDpi / 300f).coerceIn(1f, 2f)
        val outW = (A4W * scale).roundToInt()
        val outH = (A4H * scale).roundToInt()
        val ts = System.currentTimeMillis()
        val resolver = ctx.contentResolver
        var lastUri: Uri? = null

        nonEmpty.forEachIndexed { idx, sheetRows ->
            var actualDpi = (300f * scale).roundToInt()
            val bmp = try {
                Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            } catch (_: OutOfMemoryError) {
                actualDpi = 300
                Bitmap.createBitmap(A4W, A4H, Bitmap.Config.ARGB_8888)
            }
            val baos = ByteArrayOutputStream()
            try {
                val cv = Canvas(bmp)
                cv.scale(bmp.width / A4W.toFloat(), bmp.height / A4H.toFloat())
                drawSheet(cv, sheetRows, cutLines, roundCorners, largeFill)
                bmp.compress(Bitmap.CompressFormat.JPEG, 100, baos)
            } finally {
                bmp.recycle()
            }
            val tagged = injectJpegDpi(baos.toByteArray(), actualDpi)

            val fileName = if (nonEmpty.size == 1) {
                "Multi_Card_A4_${actualDpi}dpi_${ts}.jpg"
            } else {
                "Multi_Card_A4_P${idx + 1}_${actualDpi}dpi_${ts}.jpg"
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Eprint")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Could not create image")
            try {
                resolver.openOutputStream(uri)?.use { it.write(tagged) } ?: error("Could not open stream")
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                lastUri = uri
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
        }
        return lastUri
    }

    /** Export all non-empty A4 sheets into ONE single lossless multi-page PDF in Download/Eprint. Returns Uri for quick preview. */
    fun saveMultiPagePdf(
        ctx: Context,
        pages: List<List<MultiDocRow>>,
        cutLines: Boolean,
        roundCorners: Boolean,
        largeFill: Boolean
    ): Uri? {
        val nonEmpty = pages.filter { it.isNotEmpty() }
        if (nonEmpty.isEmpty()) return null
        val nameTag = if (nonEmpty.size == 1) "Multi_Card_A4" else "Multi_Card_A4_${nonEmpty.size}pages"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "${nameTag}_${System.currentTimeMillis()}.pdf")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Eprint")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Could not create PDF")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                writePagesLosslessPdf(ctx, out, nonEmpty, cutLines, roundCorners, largeFill)
            } ?: error("Could not open stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    /** Render all non-empty A4 sheets to a temp lossless PDF in cacheDir for 1-tap WhatsApp/Gmail sharing. */
    fun writeMultiPagePdfToCache(
        ctx: Context,
        pages: List<List<MultiDocRow>>,
        cutLines: Boolean,
        roundCorners: Boolean,
        largeFill: Boolean
    ): java.io.File? {
        val nonEmpty = pages.filter { it.isNotEmpty() }
        if (nonEmpty.isEmpty()) return null
        val outFile = java.io.File(ctx.cacheDir, "Multi_Card_Share_${System.nanoTime()}.pdf")
        outFile.outputStream().use { out ->
            writePagesLosslessPdf(ctx, out, nonEmpty, cutLines, roundCorners, largeFill)
        }
        return outFile
    }

    /** Send ALL non-empty A4 sheets together as one multi-page print job. */
    fun printMultiPageSheet(
        ctx: Context,
        pages: List<List<MultiDocRow>>,
        cutLines: Boolean,
        roundCorners: Boolean,
        largeFill: Boolean
    ) {
        val nonEmpty = pages.filter { it.isNotEmpty() }
        if (nonEmpty.isEmpty()) return
        val pm = ctx.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val attr = PrintAttributes.Builder()
            .setMediaSize(PrintAttributes.MediaSize.ISO_A4)
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .build()
        pm.print("Multi_Card_A4", object : PrintDocumentAdapter() {
            override fun onLayout(
                old: PrintAttributes?,
                new: PrintAttributes,
                sig: CancellationSignal,
                cb: LayoutResultCallback,
                extras: Bundle?
            ) {
                cb.onLayoutFinished(
                    PrintDocumentInfo.Builder("Multi_Card_A4.pdf")
                        .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                        .setPageCount(nonEmpty.size)
                        .build(),
                    true
                )
            }

            override fun onWrite(
                pageRanges: Array<PageRange>,
                dest: ParcelFileDescriptor,
                sig: CancellationSignal,
                cb: WriteResultCallback
            ) {
                try {
                    val doc = PdfDocument()
                    try {
                        nonEmpty.forEachIndexed { idx, sheetRows ->
                            val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, idx + 1).create())
                            page.canvas.scale(595f / A4W, 842f / A4H)
                            drawSheet(page.canvas, sheetRows, cutLines, roundCorners, largeFill)
                            doc.finishPage(page)
                        }
                        FileOutputStream(dest.fileDescriptor).use { doc.writeTo(it) }
                    } finally {
                        doc.close()
                    }
                    cb.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: Exception) {
                    cb.onWriteFailed(e.message)
                }
            }
        }, attr)
    }
}
