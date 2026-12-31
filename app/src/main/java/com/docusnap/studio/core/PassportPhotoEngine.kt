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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

enum class SizeUnit(val label: String, val toInches: Float) {
    IN("in", 1f),
    CM("cm", 1f / 2.54f),
    MM("mm", 1f / 25.4f)
}

enum class PassportSheetType(
    val label: String,
    val cols: Int,
    val maxRows: Int,
    val maxCount: Int
) {
    A4_6X7("6×7", cols = 6, maxRows = 7, maxCount = 42),
    A4_5X6("5×6", cols = 5, maxRows = 6, maxCount = 30),
    A4_5X7("5×7", cols = 5, maxRows = 7, maxCount = 35),
    SINGLE("Single", cols = 1, maxRows = 1, maxCount = 1)
}

data class PhotoEnhanceParams(
    val brightness: Float = 0f,   // -0.45..0.45
    val contrast: Float = 0f,     // -0.45..0.45
    val highlights: Float = 0f,   // -0.5..0.5
    val shadows: Float = 0f,      // -0.5..0.5
    val warmth: Float = 0f,       // -0.45..0.45
    val saturation: Float = 0f,   // -0.6..0.6
    val skinSmooth: Float = 0f    // 0..1
) {
    fun isDefault(): Boolean =
        abs(brightness) < 0.01f &&
            abs(contrast) < 0.01f &&
            abs(highlights) < 0.01f &&
            abs(shadows) < 0.01f &&
            abs(warmth) < 0.01f &&
            abs(saturation) < 0.01f &&
            skinSmooth < 0.03f
}

data class SheetLayoutSpec(
    val sheetWidthIn: Float,
    val sheetHeightIn: Float,
    val cols: Int,
    val rows: Int,
    val photoCount: Int,
    val slotWIn: Float,
    val slotHIn: Float,
    val gapXIn: Float,
    val gapYIn: Float,
    val startXIn: Float,
    val startYIn: Float
)

data class ExportOutcome(
    val message: String,
    val actualDpi: Int,
    val savedUri: Uri? = null
)

object PassportPhotoEngine {

    val dpiOptions = listOf(300, 600, 900, 1200)
    val a4SixCounts = listOf(6, 12, 24)
    val a4FiveCounts = listOf(5, 10, 15)

    /**
     * Offline smart histogram analyzer for 1-tap Auto Enhance.
     * Lifts dark/dull portraits smoothly without blowing out skin tones.
     */
    fun computeAutoEnhance(src: Bitmap): PhotoEnhanceParams {
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0) return PhotoEnhanceParams()

        val hist = IntArray(256)
        val step = max(1, (min(w, h) / 110))
        var count = 0
        var satSum = 0f

        var y = 0
        while (y < h) {
            var x = 0
            while (x < w) {
                val px = src.getPixel(x, y)
                if (Color.alpha(px) >= 180) {
                    val r = Color.red(px)
                    val g = Color.green(px)
                    val b = Color.blue(px)
                    val luma = ((0.299f * r) + (0.587f * g) + (0.114f * b)).roundToInt().coerceIn(0, 255)
                    hist[luma]++
                    val mx = max(r, max(g, b))
                    val mn = min(r, min(g, b))
                    if (mx > 0) satSum += (mx - mn).toFloat() / mx.toFloat()
                    count++
                }
                x += step
            }
            y += step
        }
        if (count < 20) return PhotoEnhanceParams(brightness = 0.05f, contrast = 0.08f, skinSmooth = 0.15f)

        fun percentile(p: Float): Int {
            val target = (count * p).roundToInt().coerceIn(1, count)
            var acc = 0
            for (i in 0..255) {
                acc += hist[i]
                if (acc >= target) return i
            }
            return 128
        }

        val p5 = percentile(0.05f)
        val p50 = percentile(0.50f)
        val p95 = percentile(0.95f)
        val spread = (p95 - p5).coerceAtLeast(30)
        val avgSat = satSum / count.toFloat()

        val brightness = when {
            p95 > 246 && p50 > 185 -> -((p50 - 175f) / 255f * 0.25f).coerceIn(0.02f, 0.08f)
            p50 < 155 -> ((162f - p50) / 255f * 0.42f).coerceIn(0.03f, 0.22f)
            else -> 0.02f
        }
        val shadows = if (p50 < 140) ((140f - p50) / 140f * 0.28f).coerceIn(0.04f, 0.30f) else 0.04f
        val highlights = if (p95 > 242) -((p95 - 242f) / 30f * 0.14f).coerceIn(0f, 0.16f) else 0.02f
        val contrast = when {
            spread < 130 -> 0.18f
            spread < 175 -> 0.11f
            spread < 210 -> 0.06f
            else -> 0f
        }
        val saturation = if (avgSat < 0.26f) 0.12f else 0.05f
        val warmth = if (p50 < 115) 0.05f else 0.02f

        return PhotoEnhanceParams(
            brightness = brightness,
            contrast = contrast,
            highlights = highlights,
            shadows = shadows,
            warmth = warmth,
            saturation = saturation,
            skinSmooth = 0.18f
        )
    }

    /**
     * Apply real-time tone & optional edge-preserving skin smoothing while preserving alpha channel.
     */
    fun applyEnhance(src: Bitmap, params: PhotoEnhanceParams): Bitmap {
        if (params.isDefault()) {
            return src.copy(Bitmap.Config.ARGB_8888, false).apply { setHasAlpha(src.hasAlpha()) }
        }
        val w = src.width
        val h = src.height
        val total = w * h
        val pxArr = IntArray(total)
        src.getPixels(pxArr, 0, w, 0, 0, w, h)

        // Precompute 256-entry tonal LUT for blazing speed
        val lut = IntArray(256)
        val brightShift = params.brightness * 0.9f
        val cFactor = (1f + params.contrast * 0.95f).coerceIn(0.4f, 2.0f)
        for (i in 0..255) {
            var v = i / 255f
            // Lift/drop shadows
            if (abs(params.shadows) > 0.005f) {
                val sw = (1f - v).pow(2f)
                v += params.shadows * 0.34f * sw
            }
            // Control highlights
            if (abs(params.highlights) > 0.005f) {
                val hw = v.pow(2f)
                v += params.highlights * 0.30f * hw
            }
            // Brightness
            v += brightShift
            // Contrast around midtone
            v = (v - 0.5f) * cFactor + 0.5f
            lut[i] = (v * 255f).roundToInt().coerceIn(0, 255)
        }

        val rWarm = (params.warmth * 28f).roundToInt()
        val bWarm = (-params.warmth * 24f).roundToInt()
        val satMul = (1f + params.saturation).coerceIn(0.2f, 1.9f)

        for (i in 0 until total) {
            val px = pxArr[i]
            val a = Color.alpha(px)
            if (a == 0) continue

            var r = lut[Color.red(px)] + rWarm
            var g = lut[Color.green(px)]
            var b = lut[Color.blue(px)] + bWarm

            if (abs(satMul - 1f) > 0.01f) {
                val luma = 0.299f * r + 0.587f * g + 0.114f * b
                r = (luma + (r - luma) * satMul).roundToInt()
                g = (luma + (g - luma) * satMul).roundToInt()
                b = (luma + (b - luma) * satMul).roundToInt()
            }

            pxArr[i] = Color.argb(a, r.coerceIn(0, 255), g.coerceIn(0, 255), b.coerceIn(0, 255))
        }

        // Edge-preserving bilateral-like smoothing (preserves eyes, eyebrows, hair & shirt edges!)
        if (params.skinSmooth > 0.04f && w > 4 && h > 4) {
            val blend = (params.skinSmooth * 0.65f).coerceIn(0f, 0.65f)
            val edgeThr = (18f + params.skinSmooth * 26f)
            val edgeThrSq = edgeThr * edgeThr * 3f
            val smoothed = pxArr.copyOf()
            val dirs = intArrayOf(-1, 1, -w, w, -w - 1, -w + 1, w - 1, w + 1)

            for (y in 1 until h - 1) {
                val row = y * w
                for (x in 1 until w - 1) {
                    val idx = row + x
                    val c = pxArr[idx]
                    val a = Color.alpha(c)
                    if (a < 180) continue
                    val cr = Color.red(c); val cg = Color.green(c); val cb = Color.blue(c)
                    var rs = cr * 2f; var gs = cg * 2f; var bs = cb * 2f; var ws = 2f
                    for (d in dirs) {
                        val n = pxArr[idx + d]
                        if (Color.alpha(n) < 180) continue
                        val nr = Color.red(n); val ng = Color.green(n); val nb = Color.blue(n)
                        val dr = nr - cr; val dg = ng - cg; val db = nb - cb
                        val dSq = (dr * dr + dg * dg + db * db).toFloat()
                        if (dSq < edgeThrSq) {
                            val wt = 1f - (dSq / edgeThrSq)
                            rs += nr * wt; gs += ng * wt; bs += nb * wt; ws += wt
                        }
                    }
                    if (ws > 2.2f) {
                        val mr = rs / ws; val mg = gs / ws; val mb = bs / ws
                        val or = (cr * (1f - blend) + mr * blend).roundToInt().coerceIn(0, 255)
                        val og = (cg * (1f - blend) + mg * blend).roundToInt().coerceIn(0, 255)
                        val ob = (cb * (1f - blend) + mb * blend).roundToInt().coerceIn(0, 255)
                        smoothed[idx] = Color.argb(a, or, og, ob)
                    }
                }
            }
            return Bitmap.createBitmap(smoothed, w, h, Bitmap.Config.ARGB_8888).apply { setHasAlpha(src.hasAlpha()) }
        }

        return Bitmap.createBitmap(pxArr, w, h, Bitmap.Config.ARGB_8888).apply { setHasAlpha(src.hasAlpha()) }
    }

    /** Flatten cutout over chosen background color (or keep transparent if null). */
    fun compositeOverBackground(fg: Bitmap, bgColor: Int?): Bitmap {
        val out = Bitmap.createBitmap(fg.width, fg.height, Bitmap.Config.ARGB_8888)
        out.setHasAlpha(bgColor == null)
        val cv = Canvas(out)
        if (bgColor != null) cv.drawColor(bgColor)
        cv.drawBitmap(fg, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        return out
    }

    /**
     * Build a crisp passport photo tile at exact aspect/DPI dimensions with optional stroke border.
     * Stretches/fits cleanly to targetW × targetH without unwanted edge cropping.
     */
    fun buildPassportTile(
        croppedPhoto: Bitmap,
        widthIn: Float,
        heightIn: Float,
        dpi: Int,
        bgColor: Int?,
        strokeColor: Int?,
        strokeWidthDpLike: Float
    ): Bitmap {
        val rawW = (widthIn * dpi).roundToInt().coerceAtLeast(100)
        val rawH = (heightIn * dpi).roundToInt().coerceAtLeast(100)
        val maxSide = 2600f
        val scale = if (max(rawW, rawH) > maxSide) maxSide / max(rawW, rawH).toFloat() else 1f
        val tw = (rawW * scale).roundToInt().coerceAtLeast(1)
        val th = (rawH * scale).roundToInt().coerceAtLeast(1)

        val tile = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        val cv = Canvas(tile)
        cv.drawColor(bgColor ?: Color.WHITE)
        val srcRatio = croppedPhoto.width.toFloat() / croppedPhoto.height.toFloat().coerceAtLeast(1f)
        val dstRatio = tw.toFloat() / th.toFloat().coerceAtLeast(1f)
        val srcRect = if (srcRatio > dstRatio) {
            val cw = (croppedPhoto.height * dstRatio).roundToInt().coerceIn(1, croppedPhoto.width)
            val left = (croppedPhoto.width - cw) / 2
            android.graphics.Rect(left, 0, left + cw, croppedPhoto.height)
        } else {
            val ch = (croppedPhoto.width / dstRatio).roundToInt().coerceIn(1, croppedPhoto.height)
            val top = ((croppedPhoto.height - ch) * 0.25f).roundToInt().coerceIn(0, croppedPhoto.height - ch)
            android.graphics.Rect(0, top, croppedPhoto.width, top + ch)
        }
        cv.drawBitmap(
            croppedPhoto,
            srcRect,
            RectF(0f, 0f, tw.toFloat(), th.toFloat()),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        )
        if (strokeColor != null && strokeWidthDpLike > 0.2f) {
            val strokePx = (min(tw, th) * (strokeWidthDpLike / 220f)).coerceAtLeast(1.5f)
            val half = strokePx / 2f
            val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = strokePx
                color = strokeColor
            }
            cv.drawRect(half, half, tw - half, th - half, borderPaint)
        }
        return tile
    }

    /**
     * Indian photo-studio sheet geometry in inches:
     * - A4 (8.268 × 11.693 in): STRICTLY 6 per row across top first (6, 8, 12, 24).
     * - 4×6 Landscape (6.0 × 4.0 in): supports 5-per-row (5, 10), 4-per-row (8), and 3-per-row (6).
     * - Single: exact photo dimensions.
     */
    fun computeSheetSpec(
        sheetType: PassportSheetType,
        count: Int,
        photoWidthIn: Float,
        photoHeightIn: Float
    ): SheetLayoutSpec {
        val safeW = photoWidthIn.coerceIn(0.4f, 6f)
        val safeH = photoHeightIn.coerceIn(0.4f, 6f)
        return when (sheetType) {
            PassportSheetType.SINGLE -> SheetLayoutSpec(
                sheetWidthIn = safeW,
                sheetHeightIn = safeH,
                cols = 1,
                rows = 1,
                photoCount = 1,
                slotWIn = safeW,
                slotHIn = safeH,
                gapXIn = 0f,
                gapYIn = 0f,
                startXIn = 0f,
                startYIn = 0f
            )
            PassportSheetType.A4_6X7 -> {
                val sheetW = 8.2677f
                val sheetH = 11.6929f
                val cols = 6
                val safeCount = count.coerceIn(1, 42)
                val rows = (safeCount + cols - 1) / cols
                val marginX = 0.14f
                val marginY = 0.16f
                val gapX = 0.055f
                val gapY = 0.085f
                val availW = sheetW - marginX * 2f - gapX * (cols - 1)
                val availH = sheetH - marginY * 2f - gapY * (sheetType.maxRows - 1)
                val fitScale = min(1f, min(availW / (safeW * cols), availH / (safeH * sheetType.maxRows)))
                val slotW = safeW * fitScale
                val slotH = safeH * fitScale
                val totalRowW = slotW * cols + gapX * (cols - 1)
                val startX = (sheetW - totalRowW) / 2f
                SheetLayoutSpec(
                    sheetWidthIn = sheetW,
                    sheetHeightIn = sheetH,
                    cols = cols,
                    rows = rows,
                    photoCount = safeCount,
                    slotWIn = slotW,
                    slotHIn = slotH,
                    gapXIn = gapX,
                    gapYIn = gapY,
                    startXIn = startX,
                    startYIn = marginY
                )
            }
            PassportSheetType.A4_5X6 -> {
                // Slightly larger studio photos: 5 per row × up to 6 rows (max 30) on upright Portrait A4
                val sheetW = 8.2677f
                val sheetH = 11.6929f
                val cols = 5
                val safeCount = count.coerceIn(1, 30)
                val rows = (safeCount + cols - 1) / cols
                val marginX = 0.16f
                val marginY = 0.18f
                val gapX = 0.07f
                val gapY = 0.09f
                val availW = sheetW - marginX * 2f - gapX * (cols - 1)
                val availH = sheetH - marginY * 2f - gapY * (sheetType.maxRows - 1)
                // Scale UP gently to fill 5-column portrait A4 cleanly while keeping photo's exact aspect ratio
                val scaleToFit = min(availW / (safeW * cols), availH / (safeH * sheetType.maxRows))
                val slotW = safeW * scaleToFit
                val slotH = safeH * scaleToFit
                val totalRowW = slotW * cols + gapX * (cols - 1)
                val startX = (sheetW - totalRowW) / 2f
                SheetLayoutSpec(
                    sheetWidthIn = sheetW,
                    sheetHeightIn = sheetH,
                    cols = cols,
                    rows = rows,
                    photoCount = safeCount,
                    slotWIn = slotW,
                    slotHIn = slotH,
                    gapXIn = gapX,
                    gapYIn = gapY,
                    startXIn = startX,
                    startYIn = marginY
                )
            }
            PassportSheetType.A4_5X7 -> {
                // Regular passport size: 5 per row × up to 7 rows (max 35) on upright Portrait A4
                val sheetW = 8.2677f
                val sheetH = 11.6929f
                val cols = 5
                val safeCount = count.coerceIn(1, 35)
                val rows = (safeCount + cols - 1) / cols
                val marginX = 0.16f
                val marginY = 0.16f
                val gapX = 0.08f
                val gapY = 0.085f
                val availW = sheetW - marginX * 2f - gapX * (cols - 1)
                val availH = sheetH - marginY * 2f - gapY * (sheetType.maxRows - 1)
                val fitScale = min(1f, min(availW / (safeW * cols), availH / (safeH * sheetType.maxRows)))
                val slotW = safeW * fitScale
                val slotH = safeH * fitScale
                val totalRowW = slotW * cols + gapX * (cols - 1)
                val startX = (sheetW - totalRowW) / 2f
                SheetLayoutSpec(
                    sheetWidthIn = sheetW,
                    sheetHeightIn = sheetH,
                    cols = cols,
                    rows = rows,
                    photoCount = safeCount,
                    slotWIn = slotW,
                    slotHIn = slotH,
                    gapXIn = gapX,
                    gapYIn = gapY,
                    startXIn = startX,
                    startYIn = marginY
                )
            }
        }
    }

    /** Shared renderer used by live preview, JPG, PDF, and Print so all four match 1:1. */
    fun drawPassportSheet(
        cv: Canvas,
        tile: Bitmap,
        spec: SheetLayoutSpec,
        canvasWidthPx: Float,
        canvasHeightPx: Float,
        cutLines: Boolean
    ) {
        val sx = canvasWidthPx / spec.sheetWidthIn
        val sy = canvasHeightPx / spec.sheetHeightIn

        cv.drawRect(0f, 0f, canvasWidthPx, canvasHeightPx, Paint().apply { color = Color.WHITE })
        val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val cutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.rgb(120, 120, 120)
            strokeWidth = (canvasWidthPx / 900f).coerceAtLeast(1f)
            val dash = (canvasWidthPx / 180f).coerceAtLeast(4f)
            pathEffect = DashPathEffect(floatArrayOf(dash, dash * 0.7f), 0f)
        }

        for (i in 0 until spec.photoCount) {
            val col = i % spec.cols
            val row = i / spec.cols
            val left = (spec.startXIn + col * (spec.slotWIn + spec.gapXIn)) * sx
            val top = (spec.startYIn + row * (spec.slotHIn + spec.gapYIn)) * sy
            val right = left + spec.slotWIn * sx
            val bottom = top + spec.slotHIn * sy
            val dst = RectF(left, top, right, bottom)
            cv.drawBitmap(tile, null, dst, imgPaint)
            if (cutLines && spec.photoCount > 1) {
                val padX = (spec.gapXIn * sx * 0.42f).coerceAtLeast(1f)
                val padY = (spec.gapYIn * sy * 0.42f).coerceAtLeast(1f)
                val cutRect = RectF(
                    (left - padX).coerceAtLeast(1f),
                    (top - padY).coerceAtLeast(1f),
                    (right + padX).coerceAtMost(canvasWidthPx - 1f),
                    (bottom + padY).coerceAtMost(canvasHeightPx - 1f)
                )
                cv.drawRect(cutRect, cutPaint)
            }
        }
    }

    /**
     * Write exact DPI metadata (`Xdensity`, `Ydensity`, unit = DPI) into JPEG JFIF APP0 header
     * so Photoshop & print-shop PCs read 300 / 600 / 900 / 1200 DPI accurately.
     */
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
            out[13] = 1 // dots per inch
            out[14] = hi
            out[15] = lo
            out[16] = hi
            out[17] = lo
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

    /** Export JPG safely to Pictures/Eprint with JFIF DPI tag & OOM protection. */
    fun savePassportJpg(
        ctx: Context,
        croppedPhoto: Bitmap,
        widthIn: Float,
        heightIn: Float,
        sheetType: PassportSheetType,
        count: Int,
        requestedDpi: Int,
        bgColor: Int?,
        strokeColor: Int?,
        strokeWidthDpLike: Float,
        cutLines: Boolean
    ): ExportOutcome {
        val spec = computeSheetSpec(sheetType, count, widthIn, heightIn)
        val tile = buildPassportTile(croppedPhoto, widthIn, heightIn, requestedDpi, bgColor, strokeColor, strokeWidthDpLike)

        // Attempt full requested DPI; safely step down raster dimensions for giant A4 600-1200 DPI JPGs so app NEVER OOM-crashes
        val candidateDpis = listOf(requestedDpi, 600, 450, 300).distinct().filter { it <= requestedDpi }
        var renderedBytes: ByteArray? = null
        var usedDpi = requestedDpi

        try {
            for (tryDpi in candidateDpis) {
                val cw = (spec.sheetWidthIn * tryDpi).roundToInt().coerceAtLeast(100)
                val ch = (spec.sheetHeightIn * tryDpi).roundToInt().coerceAtLeast(100)
                val pixelCount = cw.toLong() * ch.toLong()
                if (sheetType != PassportSheetType.SINGLE && pixelCount > 40_000_000L && tryDpi > 300) {
                    continue
                }
                var outBmp: Bitmap? = null
                try {
                    outBmp = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
                    drawPassportSheet(Canvas(outBmp), tile, spec, cw.toFloat(), ch.toFloat(), cutLines)
                    val baos = ByteArrayOutputStream()
                    outBmp.compress(Bitmap.CompressFormat.JPEG, 100, baos)
                    renderedBytes = injectJpegDpi(baos.toByteArray(), tryDpi)
                    usedDpi = tryDpi
                    break
                } catch (_: OutOfMemoryError) {
                    System.gc()
                } finally {
                    outBmp?.recycle()
                }
            }
        } finally {
            tile.recycle()
        }
        val finalBytes = renderedBytes ?: error("Not enough memory to render JPG")

        val tag = when (sheetType) {
            PassportSheetType.SINGLE -> "Passport_${usedDpi}dpi"
            PassportSheetType.A4_6X7 -> "Passport_A4_6x7_${count}pcs_${usedDpi}dpi"
            PassportSheetType.A4_5X6 -> "Passport_A4_5x6_${count}pcs_${usedDpi}dpi"
            PassportSheetType.A4_5X7 -> "Passport_A4_5x7_${count}pcs_${usedDpi}dpi"
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "${tag}_${System.currentTimeMillis()}.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Eprint")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Could not create image")
        try {
            resolver.openOutputStream(uri)?.use { it.write(finalBytes) } ?: error("Could not open stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }

        val note = if (usedDpi < requestedDpi) {
            "Saved JPG at ${usedDpi} DPI"
        } else {
            "Saved ${usedDpi} DPI JPG"
        }
        return ExportOutcome(note, usedDpi, uri)
    }

    /** Export lossless PDFBox PDF at crisp 300 DPI sheet raster with ZERO JPEG compression loss. */
    fun savePassportPdf(
        ctx: Context,
        croppedPhoto: Bitmap,
        widthIn: Float,
        heightIn: Float,
        sheetType: PassportSheetType,
        count: Int,
        dpi: Int,
        bgColor: Int?,
        strokeColor: Int?,
        strokeWidthDpLike: Float,
        cutLines: Boolean
    ): ExportOutcome {
        PDFBoxResourceLoader.init(ctx.applicationContext)
        val spec = computeSheetSpec(sheetType, count, widthIn, heightIn)
        val tile = buildPassportTile(croppedPhoto, widthIn, heightIn, dpi, bgColor, strokeColor, strokeWidthDpLike)

        val pageWPt = spec.sheetWidthIn * 72f
        val pageHPt = spec.sheetHeightIn * 72f
        val renderDpi = if (sheetType == PassportSheetType.SINGLE) dpi.coerceIn(300, 600) else 300
        val sheetW = (spec.sheetWidthIn * renderDpi).roundToInt().coerceIn(100, 4096)
        val sheetH = (spec.sheetHeightIn * renderDpi).roundToInt().coerceIn(100, 4096)

        val tag = when (sheetType) {
            PassportSheetType.SINGLE -> "Passport_${renderDpi}dpi"
            PassportSheetType.A4_6X7 -> "Passport_A4_6x7_${count}pcs_${renderDpi}dpi"
            PassportSheetType.A4_5X6 -> "Passport_A4_5x6_${count}pcs_${renderDpi}dpi"
            PassportSheetType.A4_5X7 -> "Passport_A4_5x7_${count}pcs_${renderDpi}dpi"
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "${tag}_${System.currentTimeMillis()}.pdf")
            put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/Eprint")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = ctx.contentResolver
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("Could not create PDF")
        val sheetBmp = try {
            Bitmap.createBitmap(sheetW, sheetH, Bitmap.Config.ARGB_8888)
        } catch (e: OutOfMemoryError) {
            tile.recycle()
            throw e
        }
        try {
            drawPassportSheet(Canvas(sheetBmp), tile, spec, sheetW.toFloat(), sheetH.toFloat(), cutLines)
            resolver.openOutputStream(uri)?.use { out ->
                PDDocument().use { doc ->
                    val page = PDPage(PDRectangle(pageWPt, pageHPt))
                    doc.addPage(page)
                    val pdImg = LosslessFactory.createFromImage(doc, sheetBmp)
                    PDPageContentStream(doc, page).use { cs ->
                        cs.drawImage(pdImg, 0f, 0f, pageWPt, pageHPt)
                    }
                    doc.save(out)
                }
            } ?: error("Could not open stream")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            return ExportOutcome("Saved ${renderDpi} DPI PDF", renderDpi, uri)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        } finally {
            sheetBmp.recycle()
            tile.recycle()
        }
    }

    /** Direct Android PrintManager job preserving exact physical mm/inch dimensions. */
    fun printPassportSheet(
        ctx: Context,
        croppedPhoto: Bitmap,
        widthIn: Float,
        heightIn: Float,
        sheetType: PassportSheetType,
        count: Int,
        dpi: Int,
        bgColor: Int?,
        strokeColor: Int?,
        strokeWidthDpLike: Float,
        cutLines: Boolean
    ) {
        val spec = computeSheetSpec(sheetType, count, widthIn, heightIn)
        val tile = buildPassportTile(croppedPhoto, widthIn, heightIn, dpi, bgColor, strokeColor, strokeWidthDpLike)
        val pm = ctx.getSystemService(Context.PRINT_SERVICE) as PrintManager
        val media = PrintAttributes.MediaSize.ISO_A4
        val attrs = PrintAttributes.Builder()
            .setMediaSize(media)
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            .setResolution(PrintAttributes.Resolution("eprint", "Eprint ${dpi} DPI", dpi, dpi))
            .build()

        pm.print("Eprint Passport Sheet", object : PrintDocumentAdapter() {
            override fun onLayout(
                old: PrintAttributes?,
                new: PrintAttributes,
                cancel: CancellationSignal,
                cb: LayoutResultCallback,
                extras: Bundle?
            ) {
                cb.onLayoutFinished(
                    PrintDocumentInfo.Builder("Eprint_Passport.pdf")
                        .setContentType(PrintDocumentInfo.CONTENT_TYPE_PHOTO)
                        .setPageCount(1)
                        .build(),
                    true
                )
            }

            override fun onWrite(
                pages: Array<PageRange>,
                dest: ParcelFileDescriptor,
                cancel: CancellationSignal,
                cb: WriteResultCallback
            ) {
                try {
                    val pageWPt = (spec.sheetWidthIn * 72f).roundToInt().coerceAtLeast(72)
                    val pageHPt = (spec.sheetHeightIn * 72f).roundToInt().coerceAtLeast(72)
                    val doc = PdfDocument()
                    try {
                        val page = doc.startPage(PdfDocument.PageInfo.Builder(pageWPt, pageHPt, 1).create())
                        drawPassportSheet(page.canvas, tile, spec, pageWPt.toFloat(), pageHPt.toFloat(), cutLines)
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

            override fun onFinish() {
                if (!tile.isRecycled) tile.recycle()
            }
        }, attrs)
    }
}
