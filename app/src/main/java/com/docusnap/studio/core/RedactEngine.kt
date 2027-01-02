package com.docusnap.studio.core

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.provider.MediaStore
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.OutputStream
import kotlin.coroutines.resume
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class RedactMaskStyle(val label: String) {
    BLUR("Blur"),
    PIXELATE("Pixelate"),
    WHITE("White Strip")
}

data class RedactRegion(
    val id: Int,
    val rect: RectF, // normalized 0f..1f coordinates (left, top, right, bottom)
    val style: RedactMaskStyle,
    val strength: Float = 0.6f, // 0.15f..1f (used by BLUR & PIXELATE)
    val label: String = "Manual"
)

data class RedactAutoDetectResult(
    val regions: List<RedactRegion>,
    val mlKitFailed: Boolean
)

object RedactEngine {

    private val aadhaarRegex = Regex("""\b\d{4}[\s\-]?\d{4}[\s\-]?\d{4}\b""")
    private val vidRegex = Regex("""\b\d{4}[\s\-]?\d{4}[\s\-]?\d{4}[\s\-]?\d{4}\b""")
    private val panRegex = Regex("""\b[A-Z]{5}[0-9]{4}[A-Z]\b""")
    private val epicRegex = Regex("""\b[A-Z]{3}[0-9]{7}\b""")
    private val mobileRegex = Regex("""\b[6-9][0-9]{9}\b""")
    private val dobRegex = Regex("""\b(0?[1-9]|[12][0-9]|3[01])[\/\-](0?[1-9]|1[0-2])[\/\-](19|20)\d{2}\b""")

    /**
     * Offline ML Kit auto-detector for QR/barcodes + sensitive Indian ID text
     * (Aadhaar 12-digit, VID 16-digit, PAN, Voter EPIC, Mobile, DOB).
     */
    suspend fun detectSensitiveRegions(
        bmp: Bitmap,
        defaultStyle: RedactMaskStyle,
        defaultStrength: Float,
        nextIdStart: Int
    ): RedactAutoDetectResult {
        val w = bmp.width.toFloat().coerceAtLeast(1f)
        val h = bmp.height.toFloat().coerceAtLeast(1f)
        val found = mutableListOf<RedactRegion>()
        var nextId = nextIdStart
        var anyFailure = false

        val inputImage = InputImage.fromBitmap(bmp, 0)

        // 1) QR Codes & Barcodes (high priority — scannable QR exposes full Aadhaar/PAN/EPIC!)
        val barcodeBoxes = suspendCancellableCoroutine<List<android.graphics.Rect>?> { cont ->
            val scanner = BarcodeScanning.getClient()
            scanner.process(inputImage)
                .addOnSuccessListener { list ->
                    val boxes = list.mapNotNull { it.boundingBox }
                    scanner.close()
                    if (cont.isActive) cont.resume(boxes)
                }
                .addOnFailureListener {
                    scanner.close()
                    if (cont.isActive) cont.resume(null)
                }
        }
        if (barcodeBoxes == null) {
            anyFailure = true
        } else {
            for (box in barcodeBoxes) {
                val padX = box.width() * 0.05f
                val padY = box.height() * 0.05f
                val r = RectF(
                    ((box.left - padX) / w).coerceIn(0f, 1f),
                    ((box.top - padY) / h).coerceIn(0f, 1f),
                    ((box.right + padX) / w).coerceIn(0f, 1f),
                    ((box.bottom + padY) / h).coerceIn(0f, 1f)
                )
                if (r.width() > 0.01f && r.height() > 0.01f) {
                    found.add(RedactRegion(nextId++, r, defaultStyle, defaultStrength, "QR"))
                }
            }
        }

        // 2) Text Recognition (Aadhaar, VID, PAN, EPIC, Mobile, DOB)
        val textLines = suspendCancellableCoroutine<List<Pair<String, android.graphics.Rect>>?> { cont ->
            val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            recognizer.process(inputImage)
                .addOnSuccessListener { visionText ->
                    val items = mutableListOf<Pair<String, android.graphics.Rect>>()
                    for (block in visionText.textBlocks) {
                        for (line in block.lines) {
                            val b = line.boundingBox
                            if (b != null) items.add(line.text to b)
                        }
                    }
                    recognizer.close()
                    if (cont.isActive) cont.resume(items)
                }
                .addOnFailureListener {
                    recognizer.close()
                    if (cont.isActive) cont.resume(null)
                }
        }
        if (textLines == null) {
            anyFailure = true
        } else {
            for ((raw, box) in textLines) {
                val upper = raw.uppercase()
                val label = when {
                    vidRegex.containsMatchIn(upper) || (Regex("\\bVID\\b").containsMatchIn(upper) && upper.count { it.isDigit() } >= 12) -> "VID"
                    aadhaarRegex.containsMatchIn(upper) -> "Aadhaar"
                    panRegex.containsMatchIn(upper) -> "PAN"
                    epicRegex.containsMatchIn(upper) -> "EPIC"
                    dobRegex.containsMatchIn(upper) -> "DOB"
                    mobileRegex.containsMatchIn(upper) -> "Mobile"
                    else -> null
                }
                if (label != null) {
                    val padX = box.width() * 0.03f + 4f
                    val padY = box.height() * 0.16f + 2f
                    val r = RectF(
                        ((box.left - padX) / w).coerceIn(0f, 1f),
                        ((box.top - padY) / h).coerceIn(0f, 1f),
                        ((box.right + padX) / w).coerceIn(0f, 1f),
                        ((box.bottom + padY) / h).coerceIn(0f, 1f)
                    )
                    if (r.width() > 0.01f && r.height() > 0.006f && !isMostlyDuplicate(found, r)) {
                        found.add(RedactRegion(nextId++, r, defaultStyle, defaultStrength, label))
                    }
                }
            }
        }

        return RedactAutoDetectResult(found, anyFailure && found.isEmpty())
    }

    private fun isMostlyDuplicate(existing: List<RedactRegion>, candidate: RectF): Boolean {
        val candArea = (candidate.width() * candidate.height()).coerceAtLeast(0.00001f)
        for (e in existing) {
            val l = max(e.rect.left, candidate.left)
            val t = max(e.rect.top, candidate.top)
            val r = min(e.rect.right, candidate.right)
            val b = min(e.rect.bottom, candidate.bottom)
            if (r > l && b > t) {
                val inter = (r - l) * (b - t)
                if (inter / candArea > 0.72f) return true
            }
        }
        return false
    }

    /**
     * Renders a crisp copy of [src] with every [RedactRegion] masked using its exact style:
     * - BLUR: smooth multi-pass soft blur (no harsh edges)
     * - PIXELATE: crisp mosaic squares
     * - WHITE: spotless solid white strip
     */
    fun renderRedactedBitmap(src: Bitmap, regions: List<RedactRegion>): Bitmap {
        val out = src.copy(Bitmap.Config.ARGB_8888, true)
        if (regions.isEmpty()) return out
        val cv = Canvas(out)
        val w = out.width.toFloat()
        val h = out.height.toFloat()
        val smoothPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val crispPaint = Paint().apply { isFilterBitmap = false; isAntiAlias = false }
        val whitePaint = Paint().apply { color = Color.WHITE; style = Paint.Style.FILL }

        for (reg in regions) {
            val l = (min(reg.rect.left, reg.rect.right) * w).roundToInt().coerceIn(0, out.width - 1)
            val t = (min(reg.rect.top, reg.rect.bottom) * h).roundToInt().coerceIn(0, out.height - 1)
            val r = (max(reg.rect.left, reg.rect.right) * w).roundToInt().coerceIn(l + 1, out.width)
            val b = (max(reg.rect.top, reg.rect.bottom) * h).roundToInt().coerceIn(t + 1, out.height)
            val rw = r - l
            val rh = b - t
            val dst = RectF(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat())

            when (reg.style) {
                RedactMaskStyle.WHITE -> {
                    cv.drawRect(dst, whitePaint)
                }
                RedactMaskStyle.PIXELATE -> {
                    val crop = Bitmap.createBitmap(src, l, t, rw, rh)
                    val s = reg.strength.coerceIn(0.15f, 1f)
                    val blockPx = (8f + s * 30f).coerceAtLeast(6f)
                    val sw = (rw / blockPx).roundToInt().coerceIn(2, max(2, rw))
                    val sh = (rh / blockPx).roundToInt().coerceIn(2, max(2, rh))
                    val tiny = Bitmap.createScaledBitmap(crop, sw, sh, true)
                    cv.drawBitmap(tiny, null, dst, crispPaint)
                    tiny.recycle()
                    crop.recycle()
                }
                RedactMaskStyle.BLUR -> {
                    val crop = Bitmap.createBitmap(src, l, t, rw, rh)
                    val s = reg.strength.coerceIn(0.15f, 1f)
                    val downFactor = (4f + s * 22f).coerceAtLeast(3f)
                    val sw = (rw / downFactor).roundToInt().coerceIn(2, max(2, rw))
                    val sh = (rh / downFactor).roundToInt().coerceIn(2, max(2, rh))
                    val step1 = Bitmap.createScaledBitmap(crop, sw, sh, true)
                    val radius = (1 + (s * 4f).roundToInt()).coerceIn(1, 5)
                    val blurredSmall = boxBlurArgb(step1, radius)
                    val smoothUp = Bitmap.createScaledBitmap(blurredSmall, rw, rh, true)
                    cv.drawBitmap(smoothUp, null, dst, smoothPaint)
                    step1.recycle()
                    blurredSmall.recycle()
                    smoothUp.recycle()
                    crop.recycle()
                }
            }
        }
        return out
    }

    /** Fast lightweight 2-pass separable box blur for smooth Gaussian-like redaction. */
    private fun boxBlurArgb(src: Bitmap, radius: Int): Bitmap {
        val w = src.width
        val h = src.height
        if (w < 2 || h < 2 || radius <= 0) return src.copy(Bitmap.Config.ARGB_8888, false)
        val pix = IntArray(w * h)
        src.getPixels(pix, 0, w, 0, 0, w, h)
        val tmp = IntArray(w * h)

        // Horizontal pass
        for (y in 0 until h) {
            val rowOff = y * w
            for (x in 0 until w) {
                var rSum = 0; var gSum = 0; var bSum = 0; var cnt = 0
                val x0 = max(0, x - radius)
                val x1 = min(w - 1, x + radius)
                for (ix in x0..x1) {
                    val c = pix[rowOff + ix]
                    rSum += (c shr 16) and 0xFF
                    gSum += (c shr 8) and 0xFF
                    bSum += c and 0xFF
                    cnt++
                }
                tmp[rowOff + x] = Color.rgb(rSum / cnt, gSum / cnt, bSum / cnt)
            }
        }
        // Vertical pass
        for (x in 0 until w) {
            for (y in 0 until h) {
                var rSum = 0; var gSum = 0; var bSum = 0; var cnt = 0
                val y0 = max(0, y - radius)
                val y1 = min(h - 1, y + radius)
                for (iy in y0..y1) {
                    val c = tmp[iy * w + x]
                    rSum += (c shr 16) and 0xFF
                    gSum += (c shr 8) and 0xFF
                    bSum += c and 0xFF
                    cnt++
                }
                pix[y * w + x] = Color.rgb(rSum / cnt, gSum / cnt, bSum / cnt)
            }
        }
        return Bitmap.createBitmap(pix, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Save redacted bitmap as crisp high-quality JPG to Pictures/Eprint. */
    fun saveRedactedJpg(ctx: Context, bmp: Bitmap, outputName: String? = null): Uri {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, outputName ?: "Masked_Doc.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Eprint")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Could not create image")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                bmp.compress(Bitmap.CompressFormat.JPEG, 100, out)
            } ?: error("Could not open stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    /** Save redacted bitmap as a clean lossless single-page PDF to Download/Eprint. */
    fun saveRedactedPdf(ctx: Context, bmp: Bitmap, outputName: String? = null): Uri {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, outputName ?: "Masked_Doc.pdf")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Eprint")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Could not create PDF")
        try {
            resolver.openOutputStream(uri)?.use { out ->
                writeBitmapPdf(out, bmp)
            } ?: error("Could not open stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private fun writeBitmapPdf(out: OutputStream, bmp: Bitmap) {
        PDDocument().use { doc ->
            val isLandscape = bmp.width > bmp.height
            val pageW = if (isLandscape) 841.89f else 595.28f
            val pageH = if (isLandscape) 595.28f else 841.89f
            val page = PDPage(PDRectangle(pageW, pageH))
            doc.addPage(page)
            val pdImg = LosslessFactory.createFromImage(doc, bmp)
            val s = min(pageW / bmp.width.toFloat(), pageH / bmp.height.toFloat())
            val dw = bmp.width * s
            val dh = bmp.height * s
            val left = (pageW - dw) * 0.5f
            val bottom = (pageH - dh) * 0.5f
            PDPageContentStream(doc, page).use { cs ->
                cs.drawImage(pdImg, left, bottom, dw, dh)
            }
            doc.save(out)
        }
    }
}
