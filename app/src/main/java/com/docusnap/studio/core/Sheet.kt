package com.docusnap.studio.core

import android.content.ContentValues
import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.os.*
import android.print.*
import android.provider.MediaStore
import java.io.FileOutputStream
import java.io.OutputStream

const val A4W = 2480
const val A4H = 3508
private const val CARD_W = 1011f // 85.6 mm at 300 DPI
private const val CARD_H = 638f  // 54 mm at 300 DPI

/** One renderer for preview, JPG, PDF and print, so all four match. */
fun drawSheet(cv: Canvas, cards: List<Bitmap?>, copies: Int, cut: Boolean) {
    val image = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    val line = Paint().apply {
        style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.GRAY
        pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }
    cv.drawRect(0f, 0f, A4W.toFloat(), A4H.toFloat(), Paint().apply { color = Color.WHITE })
    repeat(copies) { row ->
        val y = 180f + row * (CARD_H + 100f)
        cards.forEachIndexed { col, b ->
            if (b != null) {
                val x = 199f + col * (CARD_W + 60f)
                val r = RectF(x, y, x + CARD_W, y + CARD_H)
                cv.drawBitmap(b, null, r, image)
                if (cut) cv.drawRect(r, line)
            }
        }
    }
}

fun writePdf(out: OutputStream, cards: List<Bitmap?>, copies: Int, cut: Boolean) {
    val doc = PdfDocument()
    try {
        val page = doc.startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
        page.canvas.scale(595f / A4W, 842f / A4H)
        drawSheet(page.canvas, cards, copies, cut)
        doc.finishPage(page)
        doc.writeTo(out)
    } finally { doc.close() }
}

fun writeJpg(out: OutputStream, cards: List<Bitmap?>, copies: Int, cut: Boolean) {
    val b = Bitmap.createBitmap(A4W, A4H, Bitmap.Config.ARGB_8888)
    drawSheet(Canvas(b), cards, copies, cut)
    b.compress(Bitmap.CompressFormat.JPEG, 95, out)
    b.recycle()
}

fun save(ctx: Context, pdf: Boolean, write: (OutputStream) -> Unit) {
    val collection = if (pdf) MediaStore.Downloads.EXTERNAL_CONTENT_URI
    else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, "DocuSnap_${System.currentTimeMillis()}" + if (pdf) ".pdf" else ".jpg")
        put(MediaStore.MediaColumns.MIME_TYPE, if (pdf) "application/pdf" else "image/jpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, (if (pdf) "Download" else "Pictures") + "/DocuSnap")
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val resolver = ctx.contentResolver
    val uri = resolver.insert(collection, values) ?: error("Could not create file")
    try {
        resolver.openOutputStream(uri)!!.use(write)
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
}

/** Sends a true A4 PDF to the system print dialog, with no fit-to-page shrinking. */
fun printPdf(ctx: Context, write: (OutputStream) -> Unit) {
    val adapter = object : PrintDocumentAdapter() {
        override fun onLayout(old: PrintAttributes?, new: PrintAttributes, signal: CancellationSignal?, cb: LayoutResultCallback, extras: Bundle?) {
            cb.onLayoutFinished(PrintDocumentInfo.Builder("DocuSnap.pdf").setPageCount(1).build(), true)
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
        .build()
    ctx.getSystemService(PrintManager::class.java).print("DocuSnap", adapter, attrs)
}
