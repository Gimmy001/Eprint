package com.docusnap.studio.ui

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint as AndroidPaint
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.docusnap.studio.core.PdfPasswordRequiredException
import com.docusnap.studio.core.PdfWrongPasswordException
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// 10 distinct offline PDF fonts (probed from real /system/fonts TTF files so custom phone themes NEVER override them!)
private enum class EditFontFamily(val label: String, val previewFamily: FontFamily) {
    SANS("Sans", FontFamily.SansSerif),
    MEDIUM("Clean", FontFamily.SansSerif),
    LIGHT("Light", FontFamily.SansSerif),
    CONDENSED("Narrow", FontFamily.SansSerif),
    SERIF("Serif", FontFamily.Serif),
    CLASSIC("Book", FontFamily.Serif),
    MONO("Mono", FontFamily.Monospace),
    TYPEWRITER("Type", FontFamily.Monospace),
    CASUAL("Casual", FontFamily.Cursive),
    SCRIPT("Script", FontFamily.Cursive)
}

private enum class EditTextAlign(val label: String, val androidAlign: Layout.Alignment) {
    LEFT("L", Layout.Alignment.ALIGN_NORMAL),
    CENTER("C", Layout.Alignment.ALIGN_CENTER),
    RIGHT("R", Layout.Alignment.ALIGN_OPPOSITE)
}

private enum class PatchDragHandle { NONE, TL, TR, BR, BL, T, B, L, R, MOVE, ROTATE }

private enum class PdfEditTool {
    NONE, TEXT, COLOR, BG, SIZE, ROTATE, FONT, ALIGN
}

private enum class ColorTarget { TEXT, BG }

private data class PdfTextPatch(
    val id: Long,
    val pageIndex: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val text: String = "",
    val bgColor: Int = AndroidColor.WHITE,
    val useBgPatch: Boolean = true,
    val textColor: Int = AndroidColor.rgb(15, 23, 42),
    val fontSizeSp: Float = 13f, // scaled proportionally to page height (A4 = 842pt ref)
    val fontFamily: EditFontFamily = EditFontFamily.SANS,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val align: EditTextAlign = EditTextAlign.LEFT,
    val rotationDeg: Float = 0f,
    val isLineReplace: Boolean = false // true when created from tapping an existing PDF line
)

private data class DetectedPdfLine(
    val pageIndex: Int,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val text: String,
    val fontSizePt: Float
)

// ==================== THEME-IMMUNE OFFLINE FONT LOADER ====================
// IMPORTANT: Never call Typeface.create(base, Typeface.BOLD) on Android custom-theme phones —
// that falls back to the phone's local handwritten theme font! Instead load the exact base TTF
// and apply TextPaint.isFakeBoldText / TextPaint.textSkewX directly.

private object PdfSafeFonts {
    private val cache = mutableMapOf<EditFontFamily, Typeface>()

    private fun firstExisting(paths: List<String>): Typeface? {
        for (path in paths) {
            try {
                val f = File(path)
                if (f.exists() && f.canRead()) {
                    return Typeface.createFromFile(f)
                }
            } catch (_: Exception) {}
        }
        return null
    }

    fun getBase(family: EditFontFamily): Typeface {
        cache[family]?.let { return it }
        val tf = when (family) {
            EditFontFamily.SANS -> firstExisting(
                listOf(
                    "/system/fonts/Roboto-Regular.ttf",
                    "/system/fonts/DroidSans.ttf",
                    "/system/fonts/NotoSans-Regular.ttf"
                )
            ) ?: Typeface.create("sans-serif", Typeface.NORMAL)

            EditFontFamily.MEDIUM -> firstExisting(
                listOf(
                    "/system/fonts/Roboto-Medium.ttf",
                    "/system/fonts/NotoSans-Medium.ttf",
                    "/system/fonts/Roboto-Regular.ttf"
                )
            ) ?: Typeface.create("sans-serif-medium", Typeface.NORMAL)

            EditFontFamily.LIGHT -> firstExisting(
                listOf(
                    "/system/fonts/Roboto-Light.ttf",
                    "/system/fonts/Roboto-Thin.ttf",
                    "/system/fonts/NotoSans-Light.ttf"
                )
            ) ?: Typeface.create("sans-serif-light", Typeface.NORMAL)

            EditFontFamily.CONDENSED -> firstExisting(
                listOf(
                    "/system/fonts/RobotoCondensed-Regular.ttf",
                    "/system/fonts/NotoSansCondensed-Regular.ttf",
                    "/system/fonts/CarroisGothicSC-Regular.ttf"
                )
            ) ?: Typeface.create("sans-serif-condensed", Typeface.NORMAL)

            EditFontFamily.SERIF -> firstExisting(
                listOf(
                    "/system/fonts/NotoSerif-Regular.ttf",
                    "/system/fonts/DroidSerif-Regular.ttf",
                    "/system/fonts/TimesNewRoman.ttf"
                )
            ) ?: Typeface.create("serif", Typeface.NORMAL)

            EditFontFamily.CLASSIC -> firstExisting(
                listOf(
                    "/system/fonts/DroidSerif-Regular.ttf",
                    "/system/fonts/Georgia.ttf",
                    "/system/fonts/NotoSerif-Regular.ttf"
                )
            ) ?: Typeface.create("serif", Typeface.NORMAL)

            EditFontFamily.MONO -> firstExisting(
                listOf(
                    "/system/fonts/DroidSansMono.ttf",
                    "/system/fonts/RobotoMono-Regular.ttf",
                    "/system/fonts/NotoSansMono-Regular.ttf"
                )
            ) ?: Typeface.create("monospace", Typeface.NORMAL)

            EditFontFamily.TYPEWRITER -> firstExisting(
                listOf(
                    "/system/fonts/CutiveMono.ttf",
                    "/system/fonts/CourierNew.ttf",
                    "/system/fonts/DroidSansMono.ttf"
                )
            ) ?: Typeface.create("monospace", Typeface.NORMAL)

            EditFontFamily.CASUAL -> firstExisting(
                listOf(
                    "/system/fonts/ComingSoon.ttf",
                    "/system/fonts/Casual.ttf",
                    "/system/fonts/CarroisGothicSC-Regular.ttf"
                )
            ) ?: Typeface.create("casual", Typeface.NORMAL)

            EditFontFamily.SCRIPT -> firstExisting(
                listOf(
                    "/system/fonts/DancingScript-Regular.ttf",
                    "/system/fonts/ComingSoon.ttf",
                    "/system/fonts/NotoSerif-Regular.ttf"
                )
            ) ?: Typeface.create("cursive", Typeface.NORMAL)
        }
        cache[family] = tf
        return tf
    }

    /** Optional true bold TTF when available; NEVER calls Typeface.create(tf, BOLD). */
    fun getBoldFileIfExists(family: EditFontFamily): Typeface? = when (family) {
        EditFontFamily.SANS, EditFontFamily.MEDIUM -> firstExisting(listOf("/system/fonts/Roboto-Bold.ttf", "/system/fonts/NotoSans-Bold.ttf"))
        EditFontFamily.CONDENSED -> firstExisting(listOf("/system/fonts/RobotoCondensed-Bold.ttf"))
        EditFontFamily.SERIF, EditFontFamily.CLASSIC -> firstExisting(listOf("/system/fonts/NotoSerif-Bold.ttf", "/system/fonts/DroidSerif-Bold.ttf"))
        else -> null
    }
}

// ==================== STRONG OFFLINE GOV ID AI GUARD ====================

private val govPanRegex = Regex("\\b[A-Z]{5}[0-9]{4}[A-Z]\\b")
private val govAadhaarNumRegex = Regex("\\b\\d{4}[\\s-]?\\d{4}[\\s-]?\\d{4}\\b")
private val govVidRegex = Regex("\\bVID\\s*:?\\s*\\d{4}[\\s-]?\\d{4}[\\s-]?\\d{4}[\\s-]?\\d{4}\\b")
private val govEpicRegex = Regex("\\b[A-Z]{3}[0-9]{7}\\b")

private fun checkTextForGovId(raw: String): String? {
    if (raw.isBlank()) return null
    val upper = raw.uppercase(Locale.US)

    val hasAadhaarWord = upper.contains("UIDAI") ||
        upper.contains("UNIQUE IDENTIFICATION") ||
        upper.contains("AADHAAR") ||
        upper.contains("AADHAR") ||
        upper.contains("MERA AADHAAR") ||
        upper.contains("MY AADHAAR") ||
        raw.contains("आधार") ||
        raw.contains("विशिष्ट पहचान")
    if (hasAadhaarWord || govVidRegex.containsMatchIn(upper)) return "Aadhaar Card"
    if (govAadhaarNumRegex.containsMatchIn(upper) &&
        (upper.contains("GOVT. OF INDIA") || upper.contains("GOVERNMENT OF INDIA") || raw.contains("भारत सरकार") || upper.contains("DOB"))
    ) return "Aadhaar Card"

    val hasPanWord = upper.contains("INCOME TAX DEPARTMENT") ||
        upper.contains("PERMANENT ACCOUNT NUMBER") ||
        upper.contains("E-PAN") ||
        raw.contains("आयकर विभाग") ||
        raw.contains("स्थायी लेखा संख्या")
    if (hasPanWord || govPanRegex.containsMatchIn(upper)) return "PAN Card"

    val hasVoterWord = upper.contains("ELECTION COMMISSION OF INDIA") ||
        upper.contains("E-EPIC") ||
        upper.contains("ELECTOR PHOTO IDENTITY") ||
        raw.contains("निर्वाचन आयोग") ||
        raw.contains("मतदाता")
    if (hasVoterWord || (govEpicRegex.containsMatchIn(upper) && (upper.contains("ELECTOR") || upper.contains("VOTER") || upper.contains("EPIC")))) {
        return "Voter ID (EPIC)"
    }

    if (upper.contains("DRIVING LICENCE") || upper.contains("DRIVING LICENSE") ||
        upper.contains("PARIVAHAN") || upper.contains("MINISTRY OF ROAD TRANSPORT") ||
        raw.contains("ड्राइविंग लाइसेंस")
    ) return "Driving Licence"
    if (upper.contains("REPUBLIC OF INDIA") && upper.contains("PASSPORT") ||
        upper.contains("MINISTRY OF EXTERNAL AFFAIRS")
    ) return "Passport"

    return null
}

private suspend fun scanBitmapOcrText(bmp: Bitmap): String = suspendCancellableCoroutine { cont ->
    val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    cont.invokeOnCancellation { recognizer.close() }
    recognizer.process(InputImage.fromBitmap(bmp, 0))
        .addOnSuccessListener { vision ->
            recognizer.close()
            if (cont.isActive) cont.resume(vision.text)
        }
        .addOnFailureListener {
            recognizer.close()
            if (cont.isActive) cont.resume("")
        }
}

/**
 * Primary visual line detector! Uses ML Kit OCR directly on the rendered PdfRenderer bitmap
 * so EVERY line bounding box aligns 100% pixel-for-pixel with what the user sees on screen
 * (no cropBox / mediaBox / rotation / CTM offset bugs!).
 */
private suspend fun scanBitmapOcrLines(bmp: Bitmap, pageIndex: Int): List<DetectedPdfLine> =
    suspendCancellableCoroutine { cont ->
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        cont.invokeOnCancellation { recognizer.close() }
        val w = bmp.width.toFloat().coerceAtLeast(1f)
        val h = bmp.height.toFloat().coerceAtLeast(1f)
        recognizer.process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { vision ->
                recognizer.close()
                val out = mutableListOf<DetectedPdfLine>()
                vision.textBlocks.forEach { block ->
                    block.lines.forEach { line ->
                        val box = line.boundingBox ?: return@forEach
                        val txt = line.text.trim()
                        if (txt.isEmpty()) return@forEach
                        val boxHNorm = (box.height() / h).coerceIn(0.010f, 0.20f)
                        out.add(
                            DetectedPdfLine(
                                pageIndex = pageIndex,
                                left = ((box.left / w) - 0.004f).coerceIn(0f, 0.96f),
                                top = ((box.top / h) - 0.002f).coerceIn(0f, 0.97f),
                                right = ((box.right / w) + 0.006f).coerceIn(0.04f, 1f),
                                bottom = ((box.bottom / h) + 0.003f).coerceIn(0.015f, 1f),
                                text = txt,
                                // Derived from exact visual glyph height on the page!
                                fontSizePt = (boxHNorm * 842f * 0.78f).coerceIn(6.5f, 34f)
                            )
                        )
                    }
                }
                if (cont.isActive) cont.resume(out)
            }
            .addOnFailureListener {
                recognizer.close()
                if (cont.isActive) cont.resume(emptyList())
            }
    }

private suspend fun scanBitmapQrForGovId(bmp: Bitmap): String? = suspendCancellableCoroutine { cont ->
    val scanner = BarcodeScanning.getClient()
    cont.invokeOnCancellation { scanner.close() }
    scanner.process(InputImage.fromBitmap(bmp, 0))
        .addOnSuccessListener { list ->
            scanner.close()
            val hit = list.firstNotNullOfOrNull { bc ->
                val v = bc.rawValue.orEmpty()
                val u = v.uppercase(Locale.US)
                when {
                    u.contains("PRINTLETTERBARCODEDATA") || u.contains("UIDAI") || u.contains("AADHAAR") -> "Aadhaar Card"
                    govPanRegex.containsMatchIn(u) && (u.contains("NSDL") || u.contains("UTIITSL") || u.contains("PAN")) -> "PAN Card"
                    u.contains("E-EPIC") || u.contains("VOTERS.ECI.GOV.IN") -> "Voter ID (EPIC)"
                    else -> checkTextForGovId(v)
                }
            }
            if (cont.isActive) cont.resume(hit)
        }
        .addOnFailureListener {
            scanner.close()
            if (cont.isActive) cont.resume(null)
        }
}

private suspend fun detectGovIdDocument(pdfFile: File, pageCount: Int): String? {
    try {
        PDDocument.load(pdfFile).use { doc ->
            val allText = PDFTextStripper().getText(doc)
            checkTextForGovId(allText)?.let { return it }
        }
    } catch (_: Exception) {}

    val scanPages = minOf(pageCount, 3)
    for (p in 0 until scanPages) {
        val bmp = PdfToolHelper.renderPage(pdfFile, p, maxSide = 1400, forPrint = true) ?: continue
        try {
            val qrHit = scanBitmapQrForGovId(bmp)
            if (qrHit != null) return qrHit
            val ocrText = scanBitmapOcrText(bmp)
            checkTextForGovId(ocrText)?.let { return it }
        } finally {
            bmp.recycle()
        }
    }
    return null
}

/** Fallback vector extractor (only used if ML Kit OCR finds 0 lines). */
private fun extractVectorPdfLines(pdfFile: File, pageIndex: Int): List<DetectedPdfLine> {
    val lines = mutableListOf<DetectedPdfLine>()
    try {
        PDDocument.load(pdfFile).use { doc ->
            if (pageIndex !in 0 until doc.numberOfPages) return emptyList()
            val page = doc.getPage(pageIndex)
            val box = page.cropBox ?: page.mediaBox
            val pw = box.width.coerceAtLeast(1f)
            val ph = box.height.coerceAtLeast(1f)
            val stripper = object : PDFTextStripper() {
                override fun writeString(text: String?, textPositions: MutableList<TextPosition>?) {
                    val clean = text?.trim().orEmpty()
                    if (clean.isEmpty() || textPositions.isNullOrEmpty()) return
                    var minX = Float.MAX_VALUE; var minY = Float.MAX_VALUE
                    var maxX = Float.MIN_VALUE; var maxY = Float.MIN_VALUE
                    for (tp in textPositions) {
                        val x = tp.xDirAdj - box.lowerLeftX
                        val y = tp.yDirAdj
                        val w = tp.widthDirAdj
                        val h = tp.heightDir.coerceAtLeast(6f)
                        if (x < minX) minX = x
                        if (x + w > maxX) maxX = x + w
                        if (y - h < minY) minY = y - h
                        if (y + h * 0.25f > maxY) maxY = y + h * 0.25f
                    }
                    if (minX < maxX && minY < maxY) {
                        val l = (minX / pw - 0.003f).coerceIn(0f, 0.96f)
                        val t = (minY / ph - 0.002f).coerceIn(0f, 0.97f)
                        val r = (maxX / pw + 0.005f).coerceIn(l + 0.03f, 1f)
                        val b = (maxY / ph + 0.003f).coerceIn(t + 0.015f, 1f)
                        lines.add(DetectedPdfLine(pageIndex, l, t, r, b, clean, ((b - t) * 842f * 0.78f).coerceIn(6.5f, 34f)))
                    }
                }
            }
            stripper.sortByPosition = true
            stripper.startPage = pageIndex + 1
            stripper.endPage = pageIndex + 1
            stripper.getText(doc)
        }
    } catch (_: Exception) {}
    return lines
}

// ==================== COLOR MATH & AUTO-CONTRAST HELPERS ====================

private fun sampleSurroundingBgColor(bmp: Bitmap, l: Float, t: Float, r: Float, b: Float): Int {
    val w = bmp.width; val h = bmp.height
    if (w < 8 || h < 8) return AndroidColor.WHITE
    val x0 = (l * w).roundToInt().coerceIn(0, w - 1)
    val y0 = (t * h).roundToInt().coerceIn(0, h - 1)
    val x1 = (r * w).roundToInt().coerceIn(0, w - 1)
    val y1 = (b * h).roundToInt().coerceIn(0, h - 1)
    val pad = 4
    val rs = mutableListOf<Int>(); val gs = mutableListOf<Int>(); val bs = mutableListOf<Int>()
    fun grab(px: Int, py: Int) {
        val c = bmp.getPixel(px.coerceIn(0, w - 1), py.coerceIn(0, h - 1))
        rs.add((c shr 16) and 0xFF); gs.add((c shr 8) and 0xFF); bs.add(c and 0xFF)
    }
    for (i in 0..8) {
        val px = x0 + ((x1 - x0) * i / 8)
        grab(px, y0 - pad); grab(px, y1 + pad)
    }
    for (i in 0..6) {
        val py = y0 + ((y1 - y0) * i / 6)
        grab(x0 - pad, py); grab(x1 + pad, py)
    }
    if (rs.isEmpty()) return AndroidColor.WHITE
    rs.sort(); gs.sort(); bs.sort()
    val mid = rs.size / 2
    return AndroidColor.rgb(rs[mid], gs[mid], bs[mid])
}

private fun sampleRegionMedianColor(bmp: Bitmap, l: Float, t: Float, r: Float, b: Float): Int {
    val w = bmp.width; val h = bmp.height
    if (w < 8 || h < 8) return AndroidColor.WHITE
    val x0 = (l * w).roundToInt().coerceIn(0, w - 1)
    val y0 = (t * h).roundToInt().coerceIn(0, h - 1)
    val x1 = (r * w).roundToInt().coerceIn(0, w - 1)
    val y1 = (b * h).roundToInt().coerceIn(0, h - 1)
    val rs = mutableListOf<Int>(); val gs = mutableListOf<Int>(); val bs = mutableListOf<Int>()
    for (ix in 0..4) {
        for (iy in 0..4) {
            val c = bmp.getPixel(
                (x0 + ((x1 - x0) * ix / 4)).coerceIn(0, w - 1),
                (y0 + ((y1 - y0) * iy / 4)).coerceIn(0, h - 1)
            )
            rs.add((c shr 16) and 0xFF); gs.add((c shr 8) and 0xFF); bs.add(c and 0xFF)
        }
    }
    if (rs.isEmpty()) return AndroidColor.WHITE
    rs.sort(); gs.sort(); bs.sort()
    val m = rs.size / 2
    return AndroidColor.rgb(rs[m], gs[m], bs[m])
}

private fun computeContrastColors(bgArgb: Int): Pair<Color, Color> {
    val r = ((bgArgb shr 16) and 0xFF) / 255f
    val g = ((bgArgb shr 8) and 0xFF) / 255f
    val b = (bgArgb and 0xFF) / 255f
    val lum = 0.299f * r + 0.587f * g + 0.114f * b
    val hsv = FloatArray(3)
    AndroidColor.colorToHSV(bgArgb, hsv)
    val hue = hsv[0]; val sat = hsv[1]
    return if (lum > 0.55f) {
        val isTealish = sat > 0.2f && hue in 145f..215f
        val isReddish = sat > 0.2f && (hue < 30f || hue > 325f)
        when {
            isTealish -> Color(0xFFB91C1C) to Color(0xFF7F1D1D)
            isReddish -> Color(0xFF0F766E) to Color(0xFF1E3A8A)
            else -> Color(0xFF0F766E) to Color(0xFFB91C1C)
        }
    } else {
        Color(0xFFFDE047) to Color(0xFF2DD4BF)
    }
}

private fun toHexString(argb: Int): String = String.format(Locale.US, "#%06X", argb and 0xFFFFFF)

private fun parseHexColor(input: String): Int? {
    val clean = input.trim().removePrefix("#")
    if (clean.length != 6) return null
    return try {
        (0xFF shl 24) or (clean.toLong(16).toInt() and 0xFFFFFF)
    } catch (_: Exception) {
        null
    }
}

private fun applyTextCase(src: String, mode: Int): String = when (mode % 4) {
    1 -> src.uppercase(Locale.getDefault())
    2 -> src.lowercase(Locale.getDefault())
    3 -> src.split(" ").joinToString(" ") { w ->
        if (w.isEmpty()) w else w.replaceFirstChar { it.uppercase(Locale.getDefault()) }
    }
    else -> src
}

// ==================== AUTO-SHRINK HIGH-DPI OVERLAY RENDERER ====================
// Shrinks text smoothly whenever the box is made smaller so NO line is EVER clipped or hidden!
// Uses PdfSafeFonts + fakeBoldText/textSkewX so Bold/Italic NEVER switch to phone's custom theme font!

private fun renderPatchOverlayBitmap(
    patch: PdfTextPatch,
    targetW: Int,
    targetH: Int,
    pageHeightPx: Float
): Bitmap {
    val w = targetW.coerceAtLeast(24)
    val h = targetH.coerceAtLeast(16)
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val cv = AndroidCanvas(bmp)
    if (patch.useBgPatch) {
        cv.drawColor(patch.bgColor)
    }
    if (patch.text.isNotEmpty()) {
        val padX = (w * 0.025f).coerceIn(2f, 18f)
        val padY = (h * 0.04f).coerceIn(1f, 12f)
        val usableW = (w - padX * 2f).roundToInt().coerceAtLeast(12)
        val usableH = (h - padY * 2f).coerceAtLeast(10f)

        val boldTf = if (patch.isBold) PdfSafeFonts.getBoldFileIfExists(patch.fontFamily) else null
        val chosenTf = boldTf ?: PdfSafeFonts.getBase(patch.fontFamily)

        val tp = TextPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.SUBPIXEL_TEXT_FLAG).apply {
            color = patch.textColor
            typeface = chosenTf
            isFakeBoldText = patch.isBold && boldTf == null
            textSkewX = if (patch.isItalic) -0.22f else 0f
        }

        // Start from desired proportional size, then AUTO-SHRINK until entire text fits inside (usableW, usableH)!
        val maxSize = ((patch.fontSizeSp / 842f) * pageHeightPx.coerceAtLeast(200f)).coerceIn(6f, h * 0.92f)
        var sizePx = maxSize
        val minSize = 5f
        var layout = StaticLayout.Builder.obtain(patch.text, 0, patch.text.length, tp.apply { textSize = sizePx }, usableW)
            .setAlignment(patch.align.androidAlign)
            .setLineSpacing(0f, 1.04f)
            .setIncludePad(false)
            .build()

        // Binary search downward when text overflows box height (zero clipping!)
        if (layout.height > usableH) {
            var lo = minSize
            var hi = maxSize
            var best = minSize
            for (i in 0..8) {
                val mid = (lo + hi) * 0.5f
                tp.textSize = mid
                val test = StaticLayout.Builder.obtain(patch.text, 0, patch.text.length, tp, usableW)
                    .setAlignment(patch.align.androidAlign)
                    .setLineSpacing(0f, 1.04f)
                    .setIncludePad(false)
                    .build()
                if (test.height <= usableH) {
                    best = mid
                    layout = test
                    lo = mid
                } else {
                    hi = mid
                }
            }
            tp.textSize = best
            layout = StaticLayout.Builder.obtain(patch.text, 0, patch.text.length, tp, usableW)
                .setAlignment(patch.align.androidAlign)
                .setLineSpacing(0f, 1.04f)
                .setIncludePad(false)
                .build()
        }

        val drawY = ((h - layout.height) * 0.5f).coerceAtLeast(padY)
        cv.save()
        cv.translate(padX, drawY)
        layout.draw(cv)
        cv.restore()
    }
    return bmp
}

private fun rotatePoint(px: Float, py: Float, cx: Float, cy: Float, angleRad: Float): Offset {
    val dx = px - cx; val dy = py - cy
    val c = cos(angleRad); val s = sin(angleRad)
    return Offset(cx + dx * c - dy * s, cy + dx * s + dy * c)
}

// ==================== MAIN COMPOSABLE ====================

@Composable
fun PdfEditScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    var readyFile by remember { mutableStateOf<File?>(null) }
    var fileName by remember { mutableStateOf("") }
    var pageCount by remember { mutableIntStateOf(0) }
    var pageIdx by remember { mutableIntStateOf(0) }
    var pageBmp by remember { mutableStateOf<Bitmap?>(null) }

    val patches = remember { mutableStateListOf<PdfTextPatch>() }
    val undoStack = remember { mutableStateListOf<List<PdfTextPatch>>() }
    var selectedId by remember { mutableStateOf<Long?>(null) }
    var nextPatchId by remember { mutableLongStateOf(1L) }

    // Canva-style 2-step line selection: tapping existing PDF text highlights it with a dashed cut-line box first!
    val detectedLinesMap = remember { mutableStateMapOf<Int, List<DetectedPdfLine>>() }
    var selectedLine by remember { mutableStateOf<DetectedPdfLine?>(null) }

    val overlayCache = remember { mutableMapOf<String, Bitmap>() }
    DisposableEffect(Unit) {
        onDispose {
            overlayCache.values.forEach { if (!it.isRecycled) it.recycle() }
            overlayCache.clear()
        }
    }

    // Active UI controls
    var activeTool by remember { mutableStateOf(PdfEditTool.NONE) }
    var showPlusMenu by remember { mutableStateOf(false) }
    var showTextEditor by remember { mutableStateOf(false) }
    var editingLineForDialog by remember { mutableStateOf<DetectedPdfLine?>(null) }
    var showColorWheelFor by remember { mutableStateOf<ColorTarget?>(null) }
    var colorRevertSnapshot by remember { mutableStateOf<Int?>(null) }
    var eyedropperTarget by remember { mutableStateOf<ColorTarget?>(null) }

    // Security & PDF dialogs
    var lockedTempFile by remember { mutableStateOf<File?>(null) }
    var showUnlockDialog by remember { mutableStateOf(false) }
    var unlockError by remember { mutableStateOf<String?>(null) }
    var blockedGovIdReason by remember { mutableStateOf<String?>(null) }

    var isBusy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }

    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    val selectedPatch = patches.firstOrNull { it.id == selectedId }
    val pagePatches = patches.filter { it.pageIndex == pageIdx }

    fun pushUndo() {
        if (undoStack.size >= 30) undoStack.removeAt(0)
        undoStack.add(patches.toList())
    }

    fun updateSelected(transform: (PdfTextPatch) -> PdfTextPatch) {
        val sid = selectedId ?: return
        val idx = patches.indexOfFirst { it.id == sid }
        if (idx >= 0) patches[idx] = transform(patches[idx])
    }

    fun addNewBox(initialText: String, openEditor: Boolean, useBg: Boolean = false) {
        val bmp = pageBmp ?: return
        pushUndo()
        val offsetStep = ((patches.count { it.pageIndex == pageIdx } % 4) * 0.04f)
        val l = (0.16f + offsetStep).coerceAtMost(0.45f)
        val t = (0.34f + offsetStep).coerceAtMost(0.75f)
        val r = (l + 0.52f).coerceAtMost(0.95f)
        val b = (t + 0.062f).coerceAtMost(0.95f)
        val detectedBg = sampleSurroundingBgColor(bmp, l, t, r, b)
        val newP = PdfTextPatch(
            id = nextPatchId++,
            pageIndex = pageIdx,
            left = l, top = t, right = r, bottom = b,
            text = initialText,
            bgColor = detectedBg,
            useBgPatch = useBg
        )
        patches.add(newP)
        selectedId = newP.id
        selectedLine = null
        EprintHaptics.tick(view)
        if (openEditor) {
            editingLineForDialog = null
            activeTool = PdfEditTool.TEXT
            showTextEditor = true
        }
    }

    fun openEditDialogForSelectedLine() {
        val ln = selectedLine ?: return
        editingLineForDialog = ln
        activeTool = PdfEditTool.TEXT
        showTextEditor = true
        EprintHaptics.tick(view)
    }

    /** Visual-first line detection on rendered PdfRenderer bitmap = pixel-accurate boxes! */
    fun detectLinesForPage(file: File, idx: Int, bmp: Bitmap) {
        if (detectedLinesMap.containsKey(idx)) return
        scope.launch(Dispatchers.IO) {
            val ocrLines = scanBitmapOcrLines(bmp, idx)
            val result = if (ocrLines.isNotEmpty()) ocrLines else extractVectorPdfLines(file, idx)
            withContext(Dispatchers.Main) {
                detectedLinesMap[idx] = result
            }
        }
    }

    fun loadPage(file: File, idx: Int) {
        isBusy = true
        busyLabel = "Loading page ${idx + 1}..."
        scope.launch(Dispatchers.IO) {
            val bmp = PdfToolHelper.renderPage(file, idx, maxSide = 1600, forPrint = true)
            withContext(Dispatchers.Main) {
                if (bmp != null) {
                    pageBmp = bmp
                    pageIdx = idx
                    selectedId = null
                    selectedLine = null
                    activeTool = PdfEditTool.NONE
                    eyedropperTarget = null
                    zoom = 1f; pan = Offset.Zero
                    overlayCache.values.forEach { if (!it.isRecycled) it.recycle() }
                    overlayCache.clear()
                    detectLinesForPage(file, idx, bmp)
                }
                isBusy = false
            }
        }
    }

    fun ingest(file: File, name: String, password: String?) {
        isBusy = true
        busyLabel = if (password.isNullOrEmpty()) "Scanning document safety..." else "Unlocking & scanning..."
        scope.launch(Dispatchers.IO) {
            try {
                val (unlocked, count) = PdfToolHelper.openOrUnlock(ctx, file, password)
                PDFBoxResourceLoader.init(ctx.applicationContext)

                val govHit = detectGovIdDocument(unlocked, count)
                if (govHit != null) {
                    try { unlocked.delete() } catch (_: Exception) {}
                    try { file.delete() } catch (_: Exception) {}
                    withContext(Dispatchers.Main) {
                        isBusy = false
                        showUnlockDialog = false
                        lockedTempFile = null
                        blockedGovIdReason = govHit
                    }
                    return@launch
                }

                val bmp = PdfToolHelper.renderPage(unlocked, 0, maxSide = 1600, forPrint = true)
                withContext(Dispatchers.Main) {
                    readyFile = unlocked
                    fileName = name
                    pageCount = count
                    pageIdx = 0
                    pageBmp = bmp
                    patches.clear()
                    undoStack.clear()
                    detectedLinesMap.clear()
                    overlayCache.values.forEach { if (!it.isRecycled) it.recycle() }
                    overlayCache.clear()
                    selectedId = null
                    selectedLine = null
                    activeTool = PdfEditTool.NONE
                    eyedropperTarget = null
                    zoom = 1f; pan = Offset.Zero
                    showUnlockDialog = false; unlockError = null; lockedTempFile = null
                    isBusy = false
                    EprintHaptics.confirm(view)
                    if (bmp != null) detectLinesForPage(unlocked, 0, bmp)
                }
            } catch (_: PdfPasswordRequiredException) {
                withContext(Dispatchers.Main) {
                    isBusy = false; lockedTempFile = file; fileName = name; unlockError = null; showUnlockDialog = true
                }
            } catch (_: PdfWrongPasswordException) {
                withContext(Dispatchers.Main) {
                    isBusy = false; unlockError = "Wrong password — try again"; showUnlockDialog = true
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    isBusy = false; showUnlockDialog = false; EprintNotifier.notifyError("Cannot open PDF")
                }
            }
        }
    }

    val pdfPicker = rememberLauncherForActivityResult(OpenDocument()) { uri: Uri? ->
        if (uri != null) {
            isBusy = true; busyLabel = "Reading PDF..."
            scope.launch(Dispatchers.IO) {
                try {
                    val name = PdfToolHelper.queryName(ctx, uri, "Document.pdf")
                    val tmp = PdfToolHelper.copyToCache(ctx, uri, "edit")
                    withContext(Dispatchers.Main) { ingest(tmp, name, null) }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError("Cannot read PDF") }
                }
            }
        }
    }

    fun buildEditedPdfToCache(): File {
        val src = readyFile ?: error("No PDF")
        val snap = patches.toList()
        PDFBoxResourceLoader.init(ctx.applicationContext)
        val out = File(ctx.cacheDir, "Edited_PDF_${System.nanoTime()}.pdf")
        PDDocument.load(src).use { doc ->
            snap.forEach { p ->
                if (p.pageIndex in 0 until doc.numberOfPages) {
                    val page = doc.getPage(p.pageIndex)
                    val mb = page.cropBox ?: page.mediaBox
                    val pw = mb.width
                    val ph = mb.height
                    val xPt = mb.lowerLeftX + pw * p.left
                    val wPt = pw * (p.right - p.left)
                    val hPt = ph * (p.bottom - p.top)
                    val yPt = mb.lowerLeftY + ph * (1f - p.bottom)
                    val scalePx = 300f / 72f
                    val ovBmp = renderPatchOverlayBitmap(
                        p,
                        (wPt * scalePx).roundToInt().coerceIn(24, 2480),
                        (hPt * scalePx).roundToInt().coerceIn(16, 2480),
                        ph * scalePx
                    )
                    try {
                        val pdImg = LosslessFactory.createFromImage(doc, ovBmp)
                        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                            if (p.rotationDeg != 0f) {
                                val cx = xPt + wPt * 0.5f
                                val cy = yPt + hPt * 0.5f
                                val rad = (-p.rotationDeg * PI / 180.0).toFloat()
                                val m = com.tom_roush.pdfbox.util.Matrix.getTranslateInstance(cx, cy)
                                m.concatenate(com.tom_roush.pdfbox.util.Matrix.getRotateInstance(rad.toDouble(), 0f, 0f))
                                m.concatenate(com.tom_roush.pdfbox.util.Matrix.getTranslateInstance(-cx, -cy))
                                cs.saveGraphicsState()
                                cs.transform(m)
                                cs.drawImage(pdImg, xPt, yPt, wPt, hPt)
                                cs.restoreGraphicsState()
                            } else {
                                cs.drawImage(pdImg, xPt, yPt, wPt, hPt)
                            }
                        }
                    } finally {
                        ovBmp.recycle()
                    }
                }
            }
            doc.save(out)
        }
        return out
    }

    fun saveOutput() {
        if (readyFile == null) return
        isBusy = true
        busyLabel = "Saving lossless edited PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val out = buildEditedPdfToCache()
                val uri = PdfToolHelper.savePdfFileToDownloads(ctx, out, "Edited_PDF_${System.currentTimeMillis()}.pdf")
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintNotifier.notifyPdfSaved(savedUri = uri)
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError("Save failed") }
            }
        }
    }

    fun shareOutput() {
        if (readyFile == null) return
        isBusy = true
        busyLabel = "Preparing PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val out = buildEditedPdfToCache()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintShareHelper.shareCacheFile(ctx, out, "application/pdf", "Share Edited PDF")
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError("Share failed") }
            }
        }
    }

    BackHandler(onBack = onBack)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A141A))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        // ==================== TOP BAR WITH TEAL `+` DROPDOWN ====================
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            Surface(
                onClick = onBack,
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF142631),
                border = BorderStroke(1.dp, Color(0xFF254454))
            ) {
                Box(Modifier.padding(8.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back", tint = Color.White, modifier = Modifier.size(18.dp))
                }
            }

            if (readyFile != null) {
                Box {
                    Surface(
                        onClick = { showPlusMenu = true; EprintHaptics.tick(view) },
                        shape = CircleShape,
                        color = Color(0xFF0D9488),
                        border = BorderStroke(1.2.dp, Color(0xFF2DD4BF)),
                        modifier = Modifier.size(34.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Add, "Add", tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                    }
                    DropdownMenu(
                        expanded = showPlusMenu,
                        onDismissRequest = { showPlusMenu = false },
                        containerColor = Color(0xFF13242E)
                    ) {
                        DropdownMenuItem(
                            text = { Text("Add Text (No BG)", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                            leadingIcon = { Icon(Icons.Default.TextFields, null, tint = Color(0xFF2DD4BF), modifier = Modifier.size(18.dp)) },
                            onClick = { showPlusMenu = false; addNewBox("", openEditor = true, useBg = false) }
                        )
                        DropdownMenuItem(
                            text = { Text("Add BG Patch", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                            leadingIcon = { Icon(Icons.Default.FormatColorFill, null, tint = Color(0xFF2DD4BF), modifier = Modifier.size(18.dp)) },
                            onClick = { showPlusMenu = false; addNewBox("", openEditor = false, useBg = true) }
                        )
                        DropdownMenuItem(
                            text = { Text("Today's Date", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                            leadingIcon = { Icon(Icons.Default.CalendarToday, null, tint = Color(0xFF2DD4BF), modifier = Modifier.size(18.dp)) },
                            onClick = {
                                showPlusMenu = false
                                val today = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Date())
                                addNewBox(today, openEditor = false, useBg = false)
                                EprintNotifier.notifyInfo("Date added: $today")
                            }
                        )
                    }
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text("Edit PDF", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (readyFile != null) "Pg ${pageIdx + 1}/$pageCount • ${pagePatches.size} edit(s)"
                    else EprintLang.t("Offline • Gov IDs blocked", "ऑफ़लाइन • सरकारी ID ब्लॉक"),
                    color = Color(0xFF2DD4BF),
                    fontSize = 9.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (readyFile != null) {
                if (pageCount > 1) {
                    IconButton(onClick = { if (!isBusy && pageIdx > 0) loadPage(readyFile!!, pageIdx - 1) }, modifier = Modifier.size(26.dp)) {
                        Icon(Icons.Default.ChevronLeft, null, tint = Color.White)
                    }
                    Text("${pageIdx + 1}/$pageCount", color = Color(0xFF2DD4BF), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    IconButton(onClick = { if (!isBusy && pageIdx < pageCount - 1) loadPage(readyFile!!, pageIdx + 1) }, modifier = Modifier.size(26.dp)) {
                        Icon(Icons.Default.ChevronRight, null, tint = Color.White)
                    }
                }
                if (zoom > 1.05f) {
                    Surface(
                        onClick = { zoom = 1f; pan = Offset.Zero; EprintHaptics.tick(view) },
                        shape = RoundedCornerShape(7.dp),
                        color = Color(0xFF152A35),
                        border = BorderStroke(1.dp, Color(0xFF2DD4BF))
                    ) {
                        Text("Fit", color = Color(0xFF2DD4BF), fontSize = 9.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp))
                    }
                }
                if (undoStack.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            val prev = undoStack.removeAt(undoStack.lastIndex)
                            patches.clear(); patches.addAll(prev)
                            selectedId = null
                            selectedLine = null
                            activeTool = PdfEditTool.NONE
                            EprintHaptics.tick(view)
                        },
                        modifier = Modifier.size(30.dp)
                    ) {
                        Icon(Icons.Default.Undo, "Undo", tint = Color(0xFF2DD4BF), modifier = Modifier.size(18.dp))
                    }
                }
            }
        }

        // ==================== CANVAS AREA ====================
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            val bmp = pageBmp
            if (readyFile == null || bmp == null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(76.dp)
                            .background(Brush.linearGradient(listOf(Color(0xFFEF4444), Color(0xFFF97316))), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.EditNote, null, tint = Color.White, modifier = Modifier.size(38.dp))
                    }
                    Text(
                        EprintLang.t("Edit PDF Offline (HOT)", "PDF ऑफ़लाइन एडिट करें (HOT)"),
                        color = Color.White,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.ExtraBold,
                        textAlign = TextAlign.Center
                    )
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFF13242E),
                        border = BorderStroke(1.2.dp, Color(0xFFF59E0B).copy(alpha = 0.7f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Default.Shield, null, tint = Color(0xFFFBBF24), modifier = Modifier.size(16.dp))
                                Text(EprintLang.t("Important Safety Notice", "ज़रूरी सुरक्षा सूचना"), color = Color(0xFFFDE68A), fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                            }
                            Text("✅ सही उपयोग: रिज़्यूमे, आवेदन पत्र, इनवॉइस, नोट्स व फ़ॉर्म की छोटी गलतियाँ (हिंदी, English, Math) सुधारें।", color = Color(0xFFCBD5E1), fontSize = 11.sp, lineHeight = 15.sp)
                            Text("🚫 सख़्त मनाही: Aadhaar, PAN, Voter ID, Driving Licence, Passport या कोई भी सरकारी पहचान पत्र इसमें एडिट नहीं हो सकता। AI गार्ड इसे अपने-आप ब्लॉक कर देगा।", color = Color(0xFFFCA5A5), fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Button(
                        onClick = { pdfPicker.launch(arrayOf("application/pdf")) },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF0F766E), contentColor = Color.White),
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 14.dp)
                    ) {
                        Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Select PDF", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                }
            } else {
                val pImg = remember(bmp) { bmp.asImageBitmap() }
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(bmp, pageIdx) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val vw = size.width.toFloat()
                                val vh = size.height.toFloat()
                                val baseFit = min(vw / bmp.width.toFloat(), vh / bmp.height.toFloat()) * 0.94f
                                val dw = bmp.width * baseFit * zoom
                                val dh = bmp.height * baseFit * zoom
                                val imgL = (vw - dw) * 0.5f + pan.x
                                val imgT = (vh - dh) * 0.5f + pan.y

                                val eyeTarget = eyedropperTarget
                                if (eyeTarget != null) {
                                    val px = (((down.position.x - imgL) / dw) * bmp.width).roundToInt().coerceIn(0, bmp.width - 1)
                                    val py = (((down.position.y - imgT) / dh) * bmp.height).roundToInt().coerceIn(0, bmp.height - 1)
                                    val picked = bmp.getPixel(px, py)
                                    if (eyeTarget == ColorTarget.TEXT) updateSelected { it.copy(textColor = picked) }
                                    else updateSelected { it.copy(bgColor = picked, useBgPatch = true) }
                                    eyedropperTarget = null
                                    EprintHaptics.confirm(view)
                                    EprintNotifier.notifyInfo("Color picked: ${toHexString(picked)}")
                                    return@awaitEachGesture
                                }

                                fun sx(nx: Float) = imgL + nx * dw
                                fun sy(ny: Float) = imgT + ny * dh

                                var hitPatchId: Long? = null
                                var hitHandle = PatchDragHandle.NONE
                                val curSel = patches.firstOrNull { it.id == selectedId && it.pageIndex == pageIdx }
                                if (curSel != null) {
                                    val cl = sx(curSel.left); val ct = sy(curSel.top)
                                    val cr = sx(curSel.right); val cb = sy(curSel.bottom)
                                    val mx = (cl + cr) * 0.5f; val my = (ct + cb) * 0.5f
                                    val rad = (curSel.rotationDeg * PI / 180.0).toFloat()
                                    val rotPos = rotatePoint(mx, cb + 40f, mx, my, rad)
                                    val corners = listOf(
                                        PatchDragHandle.TL to rotatePoint(cl, ct, mx, my, rad),
                                        PatchDragHandle.TR to rotatePoint(cr, ct, mx, my, rad),
                                        PatchDragHandle.BR to rotatePoint(cr, cb, mx, my, rad),
                                        PatchDragHandle.BL to rotatePoint(cl, cb, mx, my, rad)
                                    )
                                    val edges = listOf(
                                        PatchDragHandle.T to rotatePoint(mx, ct, mx, my, rad),
                                        PatchDragHandle.B to rotatePoint(mx, cb, mx, my, rad),
                                        PatchDragHandle.L to rotatePoint(cl, my, mx, my, rad),
                                        PatchDragHandle.R to rotatePoint(cr, my, mx, my, rad)
                                    )
                                    val nc = corners.minByOrNull { (it.second - down.position).getDistance() }
                                    val ne = edges.minByOrNull { (it.second - down.position).getDistance() }
                                    val localPt = rotatePoint(down.position.x, down.position.y, mx, my, -rad)
                                    when {
                                        (rotPos - down.position).getDistance() < 46f -> { hitPatchId = curSel.id; hitHandle = PatchDragHandle.ROTATE }
                                        nc != null && (nc.second - down.position).getDistance() < 56f -> { hitPatchId = curSel.id; hitHandle = nc.first }
                                        ne != null && (ne.second - down.position).getDistance() < 48f -> { hitPatchId = curSel.id; hitHandle = ne.first }
                                        localPt.x in cl..cr && localPt.y in ct..cb -> { hitPatchId = curSel.id; hitHandle = PatchDragHandle.MOVE }
                                    }
                                }
                                if (hitPatchId == null) {
                                    val other = patches.lastOrNull { p ->
                                        if (p.pageIndex != pageIdx) return@lastOrNull false
                                        val cl = sx(p.left); val ct = sy(p.top)
                                        val cr = sx(p.right); val cb = sy(p.bottom)
                                        val mx = (cl + cr) * 0.5f; val my = (ct + cb) * 0.5f
                                        val rad = (p.rotationDeg * PI / 180.0).toFloat()
                                        val lp = rotatePoint(down.position.x, down.position.y, mx, my, -rad)
                                        lp.x in cl..cr && lp.y in ct..cb
                                    }
                                    if (other != null) {
                                        selectedId = other.id
                                        selectedLine = null
                                        hitPatchId = other.id
                                        hitHandle = PatchDragHandle.MOVE
                                        EprintHaptics.tick(view)
                                    }
                                }

                                var didPinch = false
                                var didDrag = false
                                var pushed = false
                                var lastPos = down.position
                                do {
                                    val ev = awaitPointerEvent()
                                    if (ev.changes.count { it.pressed } >= 2) {
                                        didPinch = true
                                        val nz = (zoom * ev.calculateZoom()).coerceIn(1f, 5f)
                                        val dp = ev.calculatePan()
                                        zoom = nz
                                        val maxPx = ((nz - 1f) * vw * 0.55f).coerceAtLeast(0f)
                                        val maxPy = ((nz - 1f) * vh * 0.55f).coerceAtLeast(0f)
                                        pan = if (nz <= 1.02f) Offset.Zero else Offset(
                                            (pan.x + dp.x).coerceIn(-maxPx, maxPx),
                                            (pan.y + dp.y).coerceIn(-maxPy, maxPy)
                                        )
                                        ev.changes.forEach { it.consume() }
                                    } else if (!didPinch && hitPatchId != null && hitHandle != PatchDragHandle.NONE) {
                                        val ch = ev.changes.firstOrNull { it.pressed } ?: break
                                        lastPos = ch.position
                                        if ((ch.position - down.position).getDistance() > 6f) didDrag = true
                                        val dx = (ch.position.x - ch.previousPosition.x) / dw.coerceAtLeast(1f)
                                        val dy = (ch.position.y - ch.previousPosition.y) / dh.coerceAtLeast(1f)
                                        if (!pushed && (dx != 0f || dy != 0f)) {
                                            pushUndo()
                                            pushed = true
                                        }
                                        val idx = patches.indexOfFirst { it.id == hitPatchId }
                                        if (idx >= 0) {
                                            val p = patches[idx]
                                            val minW = 0.04f; val minH = 0.014f
                                            patches[idx] = when (hitHandle) {
                                                PatchDragHandle.ROTATE -> {
                                                    val mx = sx((p.left + p.right) * 0.5f)
                                                    val my = sy((p.top + p.bottom) * 0.5f)
                                                    val deg = (atan2(ch.position.y - my, ch.position.x - mx) * 180.0 / PI).toFloat() - 90f
                                                    val norm = ((deg + 540f) % 360f) - 180f
                                                    p.copy(rotationDeg = if (abs(norm) < 4f) 0f else norm)
                                                }
                                                PatchDragHandle.TL -> p.copy(left = (p.left + dx).coerceIn(0f, p.right - minW), top = (p.top + dy).coerceIn(0f, p.bottom - minH))
                                                PatchDragHandle.TR -> p.copy(right = (p.right + dx).coerceIn(p.left + minW, 1f), top = (p.top + dy).coerceIn(0f, p.bottom - minH))
                                                PatchDragHandle.BR -> p.copy(right = (p.right + dx).coerceIn(p.left + minW, 1f), bottom = (p.bottom + dy).coerceIn(p.top + minH, 1f))
                                                PatchDragHandle.BL -> p.copy(left = (p.left + dx).coerceIn(0f, p.right - minW), bottom = (p.bottom + dy).coerceIn(p.top + minH, 1f))
                                                PatchDragHandle.T -> p.copy(top = (p.top + dy).coerceIn(0f, p.bottom - minH))
                                                PatchDragHandle.B -> p.copy(bottom = (p.bottom + dy).coerceIn(p.top + minH, 1f))
                                                PatchDragHandle.L -> p.copy(left = (p.left + dx).coerceIn(0f, p.right - minW))
                                                PatchDragHandle.R -> p.copy(right = (p.right + dx).coerceIn(p.left + minW, 1f))
                                                PatchDragHandle.MOVE -> {
                                                    val pw = p.right - p.left; val ph = p.bottom - p.top
                                                    val nl = (p.left + dx).coerceIn(0f, 1f - pw)
                                                    val nt = (p.top + dy).coerceIn(0f, 1f - ph)
                                                    p.copy(left = nl, top = nt, right = nl + pw, bottom = nt + ph)
                                                }
                                                PatchDragHandle.NONE -> p
                                            }
                                        }
                                        ch.consume()
                                    } else if (!didPinch) {
                                        val ch = ev.changes.firstOrNull { it.pressed } ?: break
                                        lastPos = ch.position
                                        if ((ch.position - down.position).getDistance() > 10f) {
                                            didDrag = true
                                            if (zoom > 1.02f) {
                                                val maxPx = ((zoom - 1f) * vw * 0.55f).coerceAtLeast(0f)
                                                val maxPy = ((zoom - 1f) * vh * 0.55f).coerceAtLeast(0f)
                                                pan = Offset(
                                                    (pan.x + (ch.position.x - ch.previousPosition.x)).coerceIn(-maxPx, maxPx),
                                                    (pan.y + (ch.position.y - ch.previousPosition.y)).coerceIn(-maxPy, maxPy)
                                                )
                                                ch.consume()
                                            }
                                        }
                                    }
                                } while (ev.changes.any { it.pressed })

                                // Clean TAP handling (NO drag, NO pinch)
                                if (!didPinch && !didDrag && hitPatchId == null) {
                                    val nx = (lastPos.x - imgL) / dw.coerceAtLeast(1f)
                                    val ny = (lastPos.y - imgT) / dh.coerceAtLeast(1f)
                                    val lines = detectedLinesMap[pageIdx].orEmpty()
                                    val hitLine = if (nx in 0f..1f && ny in 0f..1f) {
                                        lines.firstOrNull { ln ->
                                            nx in (ln.left - 0.008f)..(ln.right + 0.008f) &&
                                                ny in (ln.top - 0.005f)..(ln.bottom + 0.005f)
                                        }
                                    } else null

                                    if (hitLine != null) {
                                        // Check if an edit already covers this line -> select it instead of duplicating!
                                        val existing = patches.firstOrNull { p ->
                                            p.pageIndex == pageIdx &&
                                                abs(p.top - hitLine.top) < 0.015f &&
                                                abs(p.left - hitLine.left) < 0.03f
                                        }
                                        if (existing != null) {
                                            selectedId = existing.id
                                            selectedLine = null
                                        } else {
                                            // Step 1 of Canva-style edit: ONLY highlight with dashed cut-line box!
                                            // User clicks the highlighted amber "Edit Line" button to edit in-place.
                                            selectedId = null
                                            selectedLine = hitLine
                                            activeTool = PdfEditTool.NONE
                                        }
                                        EprintHaptics.tick(view)
                                    } else {
                                        // Tap blank space -> deselect everything cleanly!
                                        selectedId = null
                                        selectedLine = null
                                        activeTool = PdfEditTool.NONE
                                    }
                                }
                            }
                        }
                ) {
                    val baseFit = min(size.width / bmp.width.toFloat(), size.height / bmp.height.toFloat()) * 0.94f
                    val dw = bmp.width * baseFit * zoom
                    val dh = bmp.height * baseFit * zoom
                    val imgL = (size.width - dw) * 0.5f + pan.x
                    val imgT = (size.height - dh) * 0.5f + pan.y

                    drawImage(
                        image = pImg,
                        dstOffset = IntOffset(imgL.roundToInt(), imgT.roundToInt()),
                        dstSize = IntSize(dw.roundToInt().coerceAtLeast(1), dh.roundToInt().coerceAtLeast(1))
                    )

                    // Draw cached patches & text overlays
                    patches.filter { it.pageIndex == pageIdx }.forEach { p ->
                        val cl = imgL + p.left * dw
                        val ct = imgT + p.top * dh
                        val cr = imgL + p.right * dw
                        val cb = imgT + p.bottom * dh
                        val rw = (cr - cl).coerceAtLeast(8f)
                        val rh = (cb - ct).coerceAtLeast(8f)
                        val mx = (cl + cr) * 0.5f; val my = (ct + cb) * 0.5f
                        val rwi = rw.roundToInt().coerceAtLeast(8)
                        val rhi = rh.roundToInt().coerceAtLeast(8)

                        val cacheKey = "${p.id}|${p.text}|${p.bgColor}|${p.useBgPatch}|${p.textColor}|${p.fontSizeSp.roundToInt()}|${p.fontFamily.name}|${p.isBold}|${p.isItalic}|${p.align.name}|$rwi|$rhi|${dh.roundToInt()}"
                        val ov = overlayCache.getOrPut(cacheKey) {
                            if (overlayCache.size > 40) {
                                overlayCache.values.forEach { if (!it.isRecycled) it.recycle() }
                                overlayCache.clear()
                            }
                            renderPatchOverlayBitmap(p, rwi, rhi, dh)
                        }

                        val isSel = p.id == selectedId
                        val bgForContrast = if (p.useBgPatch) p.bgColor else sampleRegionMedianColor(bmp, p.left, p.top, p.right, p.bottom)
                        val (borderColor, handleColor) = computeContrastColors(bgForContrast)

                        withTransform({
                            if (p.rotationDeg != 0f) rotate(p.rotationDeg, Offset(mx, my))
                        }) {
                            drawImage(
                                image = ov.asImageBitmap(),
                                dstOffset = IntOffset(cl.roundToInt(), ct.roundToInt()),
                                dstSize = IntSize(rwi, rhi)
                            )

                            if (isSel) {
                                drawRect(color = borderColor, topLeft = Offset(cl, ct), size = Size(rw, rh), style = Stroke(width = 3f))
                                val hl = 20f; val bh = 14f; val hw = 6.5f
                                drawLine(handleColor, Offset(cl, ct), Offset(cl + hl, ct), hw, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(cl, ct), Offset(cl, ct + hl), hw, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(cr, ct), Offset(cr - hl, ct), hw, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(cr, ct), Offset(cr, ct + hl), hw, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(cr, cb), Offset(cr - hl, cb), hw, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(cr, cb), Offset(cr, cb - hl), hw, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(cl, cb), Offset(cl + hl, cb), hw, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(cl, cb), Offset(cl, cb - hl), hw, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(mx - bh, ct), Offset(mx + bh, ct), hw, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(mx - bh, cb), Offset(mx + bh, cb), hw, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(cl, my - bh), Offset(cl, my + bh), hw, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(cr, my - bh), Offset(cr, my + bh), hw, cap = StrokeCap.Round)
                                drawLine(borderColor.copy(alpha = 0.7f), Offset(mx, cb), Offset(mx, cb + 32f), 2f)
                                drawCircle(Color.White, radius = 12f, center = Offset(mx, cb + 38f))
                                drawCircle(handleColor, radius = 12f, center = Offset(mx, cb + 38f), style = Stroke(3f))
                            }
                        }
                    }

                    // Draw dashed CUT-LINE selection box around tapped existing PDF line!
                    val ln = selectedLine
                    if (ln != null && ln.pageIndex == pageIdx) {
                        val cl = imgL + ln.left * dw
                        val ct = imgT + ln.top * dh
                        val rw = ((ln.right - ln.left) * dw).coerceAtLeast(10f)
                        val rh = ((ln.bottom - ln.top) * dh).coerceAtLeast(10f)
                        drawRect(
                            color = Color(0x33F59E0B),
                            topLeft = Offset(cl, ct),
                            size = Size(rw, rh)
                        )
                        drawRect(
                            color = Color(0xFFD97706),
                            topLeft = Offset(cl, ct),
                            size = Size(rw, rh),
                            style = Stroke(width = 3f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f))
                        )
                    }
                }
            }

            // Floating amber "Edit Selected Line" pill when an existing PDF line is highlighted!
            val curLine = selectedLine
            if (curLine != null && readyFile != null) {
                Surface(
                    onClick = { openEditDialogForSelectedLine() },
                    shape = RoundedCornerShape(22.dp),
                    color = Color(0xFFF59E0B),
                    border = BorderStroke(1.5.dp, Color(0xFFFEF08A)),
                    shadowElevation = 6.dp,
                    modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Icon(Icons.Default.Edit, null, tint = Color(0xFF1C1917), modifier = Modifier.size(17.dp))
                        Text(
                            "Edit Line: ${curLine.text.take(22)}${if (curLine.text.length > 22) "…" else ""}",
                            color = Color(0xFF1C1917),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1
                        )
                    }
                }
            }

            if (eyedropperTarget != null) {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = Color(0xE60F766E),
                    border = BorderStroke(1.2.dp, Color(0xFF2DD4BF)),
                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Default.Colorize, null, tint = Color.White, modifier = Modifier.size(16.dp))
                        Text("Tap any area on PDF to pick color", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        Icon(Icons.Default.Close, "Cancel", tint = Color(0xFF99F6E4), modifier = Modifier.size(16.dp).clickable { eyedropperTarget = null })
                    }
                }
            }

            if (isBusy) PdfBusyPill(busyLabel)
        }

        // ==================== INLINE CONTEXT STRIP ====================
        if (readyFile != null && selectedPatch != null && activeTool != PdfEditTool.NONE && activeTool != PdfEditTool.TEXT) {
            Surface(
                color = Color(0xFF102029),
                border = BorderStroke(0.5.dp, Color(0xFF254454)),
                modifier = Modifier.fillMaxWidth()
            ) {
                when (activeTool) {
                    PdfEditTool.COLOR -> QuickColorStrip(
                        title = "Text",
                        swatches = listOf(AndroidColor.rgb(15, 23, 42), AndroidColor.WHITE, AndroidColor.rgb(29, 78, 216), AndroidColor.rgb(185, 28, 28), AndroidColor.rgb(15, 118, 110)),
                        selectedColor = selectedPatch.textColor,
                        onPick = { c -> updateSelected { it.copy(textColor = c) }; EprintHaptics.tick(view) },
                        onOpenWheel = { colorRevertSnapshot = selectedPatch.textColor; showColorWheelFor = ColorTarget.TEXT },
                        onDone = { activeTool = PdfEditTool.NONE },
                        onCancel = { colorRevertSnapshot?.let { old -> updateSelected { it.copy(textColor = old) } }; colorRevertSnapshot = null; activeTool = PdfEditTool.NONE }
                    )
                    PdfEditTool.BG -> QuickColorStrip(
                        title = "BG",
                        swatches = listOf(AndroidColor.WHITE, AndroidColor.rgb(252, 248, 232), AndroidColor.rgb(241, 245, 249), AndroidColor.rgb(219, 234, 254), AndroidColor.rgb(15, 23, 42)),
                        selectedColor = if (selectedPatch.useBgPatch) selectedPatch.bgColor else null,
                        showBgToggles = true,
                        useBgPatch = selectedPatch.useBgPatch,
                        onToggleNoPatch = { updateSelected { it.copy(useBgPatch = !it.useBgPatch) }; EprintHaptics.tick(view) },
                        onAutoBg = {
                            val bmp = pageBmp ?: return@QuickColorStrip
                            pushUndo()
                            val c = sampleSurroundingBgColor(bmp, selectedPatch.left, selectedPatch.top, selectedPatch.right, selectedPatch.bottom)
                            updateSelected { it.copy(bgColor = c, useBgPatch = true) }
                            EprintHaptics.tick(view)
                            EprintNotifier.notifyInfo("BG matched")
                        },
                        onPick = { c -> updateSelected { it.copy(bgColor = c, useBgPatch = true) }; EprintHaptics.tick(view) },
                        onOpenWheel = { colorRevertSnapshot = selectedPatch.bgColor; showColorWheelFor = ColorTarget.BG },
                        onDone = { activeTool = PdfEditTool.NONE },
                        onCancel = { colorRevertSnapshot?.let { old -> updateSelected { it.copy(bgColor = old) } }; colorRevertSnapshot = null; activeTool = PdfEditTool.NONE }
                    )
                    PdfEditTool.SIZE -> Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Size", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        SmallStepCircle("-") { updateSelected { it.copy(fontSizeSp = (it.fontSizeSp - 1f).coerceIn(5f, 44f)) }; EprintHaptics.tick(view) }
                        Slider(
                            value = selectedPatch.fontSizeSp,
                            onValueChange = { nv -> updateSelected { it.copy(fontSizeSp = nv) } },
                            valueRange = 5f..44f,
                            colors = SliderDefaults.colors(thumbColor = Color(0xFF2DD4BF), activeTrackColor = Color(0xFF0D9488), inactiveTrackColor = Color(0xFF243B47)),
                            modifier = Modifier.weight(1f).height(24.dp)
                        )
                        SmallStepCircle("+") { updateSelected { it.copy(fontSizeSp = (it.fontSizeSp + 1f).coerceIn(5f, 44f)) }; EprintHaptics.tick(view) }
                        Text("${selectedPatch.fontSizeSp.roundToInt()}", color = Color(0xFF2DD4BF), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(24.dp), textAlign = TextAlign.End)
                        Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable { activeTool = PdfEditTool.NONE })
                    }
                    PdfEditTool.ROTATE -> Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Angle", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        SmallStepCircle("-") { updateSelected { it.copy(rotationDeg = (it.rotationDeg - 1f).coerceIn(-180f, 180f)) }; EprintHaptics.tick(view) }
                        Slider(
                            value = selectedPatch.rotationDeg,
                            onValueChange = { nv -> updateSelected { it.copy(rotationDeg = if (abs(nv) < 3f) 0f else nv) } },
                            valueRange = -180f..180f,
                            colors = SliderDefaults.colors(thumbColor = Color(0xFF2DD4BF), activeTrackColor = Color(0xFF0D9488), inactiveTrackColor = Color(0xFF243B47)),
                            modifier = Modifier.weight(1f).height(24.dp)
                        )
                        SmallStepCircle("+") { updateSelected { it.copy(rotationDeg = (it.rotationDeg + 1f).coerceIn(-180f, 180f)) }; EprintHaptics.tick(view) }
                        Text("${selectedPatch.rotationDeg.roundToInt()}°", color = Color(0xFF2DD4BF), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(32.dp), textAlign = TextAlign.End)
                        Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable { activeTool = PdfEditTool.NONE })
                    }
                    PdfEditTool.FONT -> Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(7.dp)
                    ) {
                        Row(
                            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            EditFontFamily.entries.forEach { ff ->
                                val sel = selectedPatch.fontFamily == ff
                                Surface(
                                    onClick = { pushUndo(); updateSelected { it.copy(fontFamily = ff) }; EprintHaptics.tick(view) },
                                    shape = RoundedCornerShape(9.dp),
                                    color = if (sel) Color(0xFF0D9488) else Color(0xFF1A313D),
                                    border = BorderStroke(1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF2B4C5E))
                                ) {
                                    Text(
                                        ff.label,
                                        color = Color.White,
                                        fontSize = 12.sp,
                                        fontFamily = ff.previewFamily,
                                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                    )
                                }
                            }
                        }
                        Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(21.dp).clickable { activeTool = PdfEditTool.NONE })
                    }
                    PdfEditTool.ALIGN -> Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text("Align", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        listOf(
                            Triple(EditTextAlign.LEFT, "Left", Icons.Default.FormatAlignLeft),
                            Triple(EditTextAlign.CENTER, "Center", Icons.Default.FormatAlignCenter),
                            Triple(EditTextAlign.RIGHT, "Right", Icons.Default.FormatAlignRight)
                        ).forEach { (al, label, ic) ->
                            val sel = selectedPatch.align == al
                            Surface(
                                onClick = { updateSelected { it.copy(align = al) }; EprintHaptics.tick(view) },
                                shape = RoundedCornerShape(9.dp),
                                color = if (sel) Color(0xFF0D9488) else Color(0xFF1A313D),
                                border = BorderStroke(1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF2B4C5E)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                                    Icon(ic, null, tint = Color.White, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(label, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                        Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable { activeTool = PdfEditTool.NONE })
                    }
                    else -> {}
                }
            }
        }

        // ==================== CLEAN SINGLE-ROW SLIDING CIRCULAR TOOLBAR ====================
        if (readyFile != null) {
            Column(modifier = Modifier.fillMaxWidth().background(Color(0xFF0C1820))) {
                val hasText = selectedPatch != null && selectedPatch.text.isNotEmpty()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Distinct amber button appears whenever an existing PDF line is selected!
                    if (selectedLine != null) {
                        ToolbarCircleButton(
                            icon = Icons.Default.Edit,
                            label = "Edit Line",
                            active = true,
                            activeBg = Color(0xFFF59E0B),
                            activeBorder = Color(0xFFFEF08A),
                            activeIconTint = Color(0xFF1C1917),
                            activeLabelColor = Color(0xFFFDE047),
                            onClick = { openEditDialogForSelectedLine() }
                        )
                    }

                    ToolbarCircleButton(
                        icon = if (hasText) Icons.Default.Edit else Icons.Default.TextFields,
                        label = if (hasText) "Edit" else "Text",
                        active = activeTool == PdfEditTool.TEXT || showTextEditor,
                        onClick = {
                            if (selectedPatch != null) {
                                editingLineForDialog = null
                                activeTool = PdfEditTool.TEXT
                                showTextEditor = true
                            } else {
                                addNewBox(initialText = "", openEditor = true, useBg = false)
                            }
                            EprintHaptics.tick(view)
                        }
                    )

                    // FRONT-VIEW Patch / No BG toggle (no longer hidden inside BG strip!)
                    ToolbarCircleButton(
                        icon = if (selectedPatch?.useBgPatch == true) Icons.Default.Layers else Icons.Default.LayersClear,
                        label = if (selectedPatch?.useBgPatch == true) "Patch ON" else "No BG",
                        active = selectedPatch?.useBgPatch == true,
                        onClick = {
                            if (selectedPatch == null) {
                                EprintNotifier.notifyInfo("Select text or line first")
                            } else {
                                pushUndo()
                                updateSelected { it.copy(useBgPatch = !it.useBgPatch) }
                            }
                            EprintHaptics.tick(view)
                        }
                    )

                    ToolbarCircleButton(
                        icon = Icons.Default.Palette,
                        label = "Color",
                        active = activeTool == PdfEditTool.COLOR,
                        onClick = {
                            if (selectedPatch == null) EprintNotifier.notifyInfo("Select text first")
                            else {
                                colorRevertSnapshot = selectedPatch.textColor
                                activeTool = if (activeTool == PdfEditTool.COLOR) PdfEditTool.NONE else PdfEditTool.COLOR
                            }
                            EprintHaptics.tick(view)
                        }
                    )
                    ToolbarCircleButton(
                        icon = Icons.Default.FormatColorFill,
                        label = "BG",
                        active = activeTool == PdfEditTool.BG,
                        onClick = {
                            if (selectedPatch == null) {
                                addNewBox(initialText = "", openEditor = false, useBg = true)
                                activeTool = PdfEditTool.BG
                            } else {
                                colorRevertSnapshot = selectedPatch.bgColor
                                activeTool = if (activeTool == PdfEditTool.BG) PdfEditTool.NONE else PdfEditTool.BG
                            }
                            EprintHaptics.tick(view)
                        }
                    )
                    ToolbarCircleButton(
                        icon = Icons.Default.AutoFixHigh,
                        label = "Auto BG",
                        active = false,
                        onClick = {
                            val bmp = pageBmp ?: return@ToolbarCircleButton
                            if (selectedPatch == null) EprintNotifier.notifyInfo("Select a patch first")
                            else {
                                pushUndo()
                                val c = sampleSurroundingBgColor(bmp, selectedPatch.left, selectedPatch.top, selectedPatch.right, selectedPatch.bottom)
                                updateSelected { it.copy(bgColor = c, useBgPatch = true) }
                                EprintNotifier.notifyInfo("BG matched")
                            }
                            EprintHaptics.tick(view)
                        }
                    )
                    ToolbarCircleButton(
                        icon = Icons.Default.FormatSize,
                        label = "Size",
                        active = activeTool == PdfEditTool.SIZE,
                        onClick = {
                            if (selectedPatch == null) EprintNotifier.notifyInfo("Select text first")
                            else activeTool = if (activeTool == PdfEditTool.SIZE) PdfEditTool.NONE else PdfEditTool.SIZE
                            EprintHaptics.tick(view)
                        }
                    )
                    ToolbarCircleButton(
                        icon = Icons.Default.RotateRight,
                        label = "Rotate",
                        active = activeTool == PdfEditTool.ROTATE,
                        onClick = {
                            if (selectedPatch == null) EprintNotifier.notifyInfo("Select a box first")
                            else activeTool = if (activeTool == PdfEditTool.ROTATE) PdfEditTool.NONE else PdfEditTool.ROTATE
                            EprintHaptics.tick(view)
                        }
                    )
                    ToolbarCircleButton(
                        icon = Icons.Default.FontDownload,
                        label = "Font",
                        active = activeTool == PdfEditTool.FONT,
                        onClick = {
                            if (selectedPatch == null) EprintNotifier.notifyInfo("Select text first")
                            else activeTool = if (activeTool == PdfEditTool.FONT) PdfEditTool.NONE else PdfEditTool.FONT
                            EprintHaptics.tick(view)
                        }
                    )
                    ToolbarCircleButton(
                        icon = Icons.Default.FormatBold,
                        label = "Bold",
                        active = selectedPatch?.isBold == true,
                        onClick = {
                            if (selectedPatch == null) EprintNotifier.notifyInfo("Select text first")
                            else { pushUndo(); updateSelected { it.copy(isBold = !it.isBold) } }
                            EprintHaptics.tick(view)
                        }
                    )
                    ToolbarCircleButton(
                        icon = Icons.Default.FormatItalic,
                        label = "Italic",
                        active = selectedPatch?.isItalic == true,
                        onClick = {
                            if (selectedPatch == null) EprintNotifier.notifyInfo("Select text first")
                            else { pushUndo(); updateSelected { it.copy(isItalic = !it.isItalic) } }
                            EprintHaptics.tick(view)
                        }
                    )
                    ToolbarCircleButton(
                        icon = when (selectedPatch?.align) {
                            EditTextAlign.CENTER -> Icons.Default.FormatAlignCenter
                            EditTextAlign.RIGHT -> Icons.Default.FormatAlignRight
                            else -> Icons.Default.FormatAlignLeft
                        },
                        label = "Align",
                        active = activeTool == PdfEditTool.ALIGN,
                        onClick = {
                            if (selectedPatch == null) EprintNotifier.notifyInfo("Select text first")
                            else activeTool = if (activeTool == PdfEditTool.ALIGN) PdfEditTool.NONE else PdfEditTool.ALIGN
                            EprintHaptics.tick(view)
                        }
                    )
                    ToolbarCircleButton(
                        icon = Icons.Default.ContentCopy,
                        label = "Copy",
                        active = false,
                        onClick = {
                            val cur = selectedPatch ?: run { EprintNotifier.notifyInfo("Select a box first"); return@ToolbarCircleButton }
                            pushUndo()
                            val pw = cur.right - cur.left; val ph = cur.bottom - cur.top
                            val nl = (cur.left + 0.03f).coerceIn(0f, 1f - pw)
                            val nt = (cur.top + 0.03f).coerceIn(0f, 1f - ph)
                            val copy = cur.copy(id = nextPatchId++, left = nl, top = nt, right = nl + pw, bottom = nt + ph, isLineReplace = false)
                            patches.add(copy)
                            selectedId = copy.id
                            EprintHaptics.tick(view)
                        }
                    )
                    ToolbarCircleButton(
                        icon = Icons.Default.DeleteOutline,
                        label = "Delete",
                        active = false,
                        onClick = {
                            val cur = selectedPatch ?: run { EprintNotifier.notifyInfo("Select a box first"); return@ToolbarCircleButton }
                            pushUndo()
                            patches.removeAll { it.id == cur.id }
                            selectedId = null
                            activeTool = PdfEditTool.NONE
                            EprintHaptics.tick(view)
                        }
                    )
                }

                // Bottom Save / Open / Share row
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 10.dp, end = 10.dp, bottom = 9.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        onClick = { if (!isBusy) pdfPicker.launch(arrayOf("application/pdf")) },
                        shape = RoundedCornerShape(9.dp),
                        color = Color(0xFF1A3A4A),
                        border = BorderStroke(1.dp, Color(0xFF284656)),
                        modifier = Modifier.size(38.dp)
                    ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.FolderOpen, "New PDF", tint = Color.White, modifier = Modifier.size(18.dp)) } }
                    Button(
                        onClick = { saveOutput() },
                        enabled = !isBusy,
                        shape = RoundedCornerShape(9.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                        modifier = Modifier.weight(1f).height(38.dp)
                    ) {
                        Icon(Icons.Default.Download, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Save Edited PDF", fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Surface(
                        onClick = { if (!isBusy) shareOutput() },
                        shape = RoundedCornerShape(9.dp),
                        color = Color(0xFF1A3A4A),
                        border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                        modifier = Modifier.size(38.dp)
                    ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Share, "Share", tint = Color(0xFF2DD4BF), modifier = Modifier.size(18.dp)) } }
                }
            }
        }
    }

    // ==================== PIXELLAB-STYLE BIG TEXT EDITOR SCREEN ====================
    val lineBeingEdited = editingLineForDialog
    if (showTextEditor && (selectedPatch != null || lineBeingEdited != null)) {
        val initialTxt = lineBeingEdited?.text ?: selectedPatch?.text.orEmpty()
        val key = lineBeingEdited?.let { "line_${it.left}_${it.top}" } ?: "patch_${selectedPatch?.id}"
        var txt by remember(key) { mutableStateOf(initialTxt) }
        var caseMode by remember(key) { mutableIntStateOf(0) }
        Dialog(
            onDismissRequest = {
                showTextEditor = false
                editingLineForDialog = null
                if (activeTool == PdfEditTool.TEXT) activeTool = PdfEditTool.NONE
            },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Color(0xFF0E1D26),
                border = BorderStroke(1.5.dp, if (lineBeingEdited != null) Color(0xFFF59E0B) else Color(0xFF2DD4BF)),
                modifier = Modifier.fillMaxWidth(0.94f).fillMaxHeight(0.68f).imePadding()
            ) {
                Column(Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().background(Color(0xFF132936)).padding(horizontal = 10.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            onClick = { caseMode = (caseMode + 1) % 4; txt = applyTextCase(txt, caseMode); EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF0D9488)
                        ) { Text("TT", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)) }
                        Surface(
                            onClick = { txt = ""; EprintHaptics.tick(view) },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF3B1A1F),
                            border = BorderStroke(1.dp, Color(0xFFF87171))
                        ) { Icon(Icons.Default.DeleteOutline, "Clear", tint = Color(0xFFF87171), modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp).size(18.dp)) }
                        if (lineBeingEdited != null) {
                            Text("Edit Line", color = Color(0xFFFDE047), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = {
                            showTextEditor = false
                            editingLineForDialog = null
                            if (activeTool == PdfEditTool.TEXT) activeTool = PdfEditTool.NONE
                        }) { Text("CANCEL", color = Color(0xFFCBD5E1), fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                        Button(
                            onClick = {
                                pushUndo()
                                val bmp = pageBmp
                                if (lineBeingEdited != null && bmp != null) {
                                    // Replace the selected line EXACTLY in-place with matched BG color (zero shift, zero copy!)
                                    val bgMatch = sampleSurroundingBgColor(bmp, lineBeingEdited.left, lineBeingEdited.top, lineBeingEdited.right, lineBeingEdited.bottom)
                                    val newP = PdfTextPatch(
                                        id = nextPatchId++,
                                        pageIndex = pageIdx,
                                        left = lineBeingEdited.left,
                                        top = lineBeingEdited.top,
                                        right = lineBeingEdited.right,
                                        bottom = lineBeingEdited.bottom,
                                        text = txt,
                                        bgColor = bgMatch,
                                        useBgPatch = true,
                                        fontSizeSp = lineBeingEdited.fontSizePt.coerceIn(6.5f, 34f),
                                        isLineReplace = true
                                    )
                                    patches.add(newP)
                                    selectedId = newP.id
                                    selectedLine = null
                                } else {
                                    updateSelected { it.copy(text = txt) }
                                }
                                editingLineForDialog = null
                                showTextEditor = false
                                activeTool = PdfEditTool.NONE
                                EprintHaptics.confirm(view)
                            },
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
                        ) { Text("OK", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp) }
                    }

                    OutlinedTextField(
                        value = txt,
                        onValueChange = { txt = it },
                        placeholder = { Text("Type text (हिंदी / English / Math + − × ÷ ₹ %)", color = Color(0xFF64748B), fontSize = 14.sp) },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color.Transparent,
                            unfocusedBorderColor = Color.Transparent,
                            cursorColor = Color(0xFF2DD4BF)
                        ),
                        modifier = Modifier.fillMaxWidth().weight(1f).padding(horizontal = 6.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }

    // ==================== FULL HSV COLOR WHEEL DIALOG ====================
    val wheelTarget = showColorWheelFor
    if (wheelTarget != null && selectedPatch != null) {
        val initial = if (wheelTarget == ColorTarget.TEXT) selectedPatch.textColor else selectedPatch.bgColor
        ColorWheelPickerDialog(
            initialColor = initial,
            onDismiss = { showColorWheelFor = null },
            onEyedropper = {
                showColorWheelFor = null
                activeTool = PdfEditTool.NONE
                eyedropperTarget = wheelTarget
                EprintNotifier.notifyInfo("Tap PDF to pick color")
            },
            onConfirm = { picked ->
                pushUndo()
                if (wheelTarget == ColorTarget.TEXT) updateSelected { it.copy(textColor = picked) }
                else updateSelected { it.copy(bgColor = picked, useBgPatch = true) }
                colorRevertSnapshot = null
                showColorWheelFor = null
                activeTool = PdfEditTool.NONE
                EprintHaptics.confirm(view)
            }
        )
    }

    // ==================== BLOCKED GOV ID GLASS DIALOG ====================
    if (blockedGovIdReason != null) {
        Dialog(onDismissRequest = { blockedGovIdReason = null }) {
            Surface(shape = RoundedCornerShape(20.dp), color = Color(0xF51A1014), border = BorderStroke(1.8.dp, Color(0xFFEF4444))) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(modifier = Modifier.size(52.dp).background(Color(0xFFEF4444).copy(alpha = 0.2f), CircleShape), contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.GppBad, null, tint = Color(0xFFF87171), modifier = Modifier.size(30.dp))
                    }
                    Text("Edit Blocked!", color = Color(0xFFFCA5A5), fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
                    Text("AI Guard detected: $blockedGovIdReason", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.5.sp, textAlign = TextAlign.Center)
                    Text("सुरक्षा और कानून के कारण सरकारी पहचान पत्र (Aadhaar, PAN, Voter ID, Driving Licence, Passport) इस टूल में एडिट नहीं किए जा सकते। यह फ़ाइल ऐप से हटा दी गई है।", color = Color(0xFFCBD5E1), fontSize = 11.5.sp, lineHeight = 16.sp, textAlign = TextAlign.Center)
                    Button(
                        onClick = { blockedGovIdReason = null },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444), contentColor = Color.White),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("OK, Understand", fontWeight = FontWeight.Bold) }
                }
            }
        }
    }

    if (showUnlockDialog && lockedTempFile != null) {
        PdfUnlockGlassDialog(
            fileName = fileName,
            passwordError = unlockError,
            isBusy = isBusy,
            onDismiss = { showUnlockDialog = false; unlockError = null; lockedTempFile = null },
            onUnlock = { pw -> lockedTempFile?.let { ingest(it, fileName, pw) } }
        )
    }
}

// ==================== REUSABLE UI COMPONENTS ====================

@Composable
private fun ToolbarCircleButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    activeBg: Color = Color(0xFF0D9488),
    activeBorder: Color = Color(0xFF2DD4BF),
    activeIconTint: Color = Color.White,
    activeLabelColor: Color = Color(0xFF2DD4BF),
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Surface(
            shape = CircleShape,
            color = if (active) activeBg else Color.White,
            border = BorderStroke(if (active) 1.5.dp else 1.dp, if (active) activeBorder else Color(0xFFE2E8F0)),
            modifier = Modifier.size(38.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(imageVector = icon, contentDescription = label, tint = if (active) activeIconTint else Color(0xFF0F172A), modifier = Modifier.size(19.dp))
            }
        }
        Text(
            text = label,
            color = if (active) activeLabelColor else Color(0xFFE2E8F0),
            fontSize = 9.5.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun SmallStepCircle(symbol: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = Color(0xFF1A313D),
        border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
        modifier = Modifier.size(26.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(symbol, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
        }
    }
}

@Composable
private fun QuickColorStrip(
    title: String,
    swatches: List<Int>,
    selectedColor: Int?,
    showBgToggles: Boolean = false,
    useBgPatch: Boolean = true,
    onToggleNoPatch: () -> Unit = {},
    onAutoBg: () -> Unit = {},
    onPick: (Int) -> Unit,
    onOpenWheel: () -> Unit,
    onDone: () -> Unit,
    onCancel: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        Text(title, color = Color(0xFF94A3B8), fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Row(
            modifier = Modifier.weight(1f).horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            swatches.forEach { col ->
                val isSel = selectedColor == col
                Surface(
                    onClick = { onPick(col) },
                    shape = CircleShape,
                    color = Color(col),
                    border = BorderStroke(if (isSel) 2.2.dp else 1.dp, if (isSel) Color(0xFF2DD4BF) else Color(0xFF64748B)),
                    modifier = Modifier.size(26.dp)
                ) {}
            }
            Surface(
                onClick = onOpenWheel,
                shape = CircleShape,
                color = Color(0xFF1A313D),
                border = BorderStroke(1.5.dp, Color(0xFF2DD4BF)),
                modifier = Modifier.size(26.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.Add, "More colors", tint = Color(0xFF2DD4BF), modifier = Modifier.size(16.dp))
                }
            }
            if (showBgToggles) {
                Surface(onClick = onAutoBg, shape = RoundedCornerShape(7.dp), color = Color(0xFF152A35), border = BorderStroke(1.dp, Color(0xFF2DD4BF))) {
                    Text("Auto", color = Color(0xFF2DD4BF), fontSize = 9.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp))
                }
                Surface(onClick = onToggleNoPatch, shape = RoundedCornerShape(7.dp), color = if (!useBgPatch) Color(0xFF0D9488) else Color(0xFF152A35), border = BorderStroke(1.dp, Color(0xFF2B4C5E))) {
                    Text(if (useBgPatch) "Patch" else "No BG", color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 5.dp))
                }
            }
        }
        Icon(Icons.Default.Close, "Cancel", tint = Color(0xFFF87171), modifier = Modifier.size(21.dp).clickable(onClick = onCancel))
        Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(22.dp).clickable(onClick = onDone))
    }
}

@Composable
private fun ColorWheelPickerDialog(
    initialColor: Int,
    onDismiss: () -> Unit,
    onEyedropper: () -> Unit,
    onConfirm: (Int) -> Unit
) {
    val startHsv = remember { val h = FloatArray(3); AndroidColor.colorToHSV(initialColor, h); h }
    var hue by remember { mutableFloatStateOf(startHsv[0]) }
    var sat by remember { mutableFloatStateOf(startHsv[1]) }
    var value by remember { mutableFloatStateOf(startHsv[2]) }
    val currentArgb = AndroidColor.HSVToColor(floatArrayOf(hue, sat, value))
    var hexInput by remember { mutableStateOf(toHexString(initialColor)) }

    LaunchedEffect(hue, sat, value) {
        hexInput = toHexString(AndroidColor.HSVToColor(floatArrayOf(hue, sat, value)))
    }

    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = RoundedCornerShape(20.dp), color = Color(0xFF102029), border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))) {
            Column(modifier = Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Box(modifier = Modifier.size(44.dp).clip(CircleShape).background(Color(currentArgb)).border(2.dp, Color.White, CircleShape))
                Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = hexInput,
                        onValueChange = { raw ->
                            hexInput = raw
                            parseHexColor(raw)?.let { parsed ->
                                val h = FloatArray(3); AndroidColor.colorToHSV(parsed, h)
                                hue = h[0]; sat = h[1]; value = h[2]
                            }
                        },
                        label = { Text("Hex Code", color = Color(0xFF2DD4BF), fontSize = 10.sp) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Color.White, unfocusedTextColor = Color.White, focusedBorderColor = Color(0xFF2DD4BF), unfocusedBorderColor = Color(0xFF335769)),
                        modifier = Modifier.weight(1f)
                    )
                    Surface(onClick = onEyedropper, shape = CircleShape, color = Color(0xFF0D9488), border = BorderStroke(1.dp, Color(0xFF2DD4BF)), modifier = Modifier.size(42.dp)) {
                        Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Colorize, "Pick from PDF", tint = Color.White, modifier = Modifier.size(20.dp)) }
                    }
                }
                Canvas(
                    modifier = Modifier.size(210.dp).clip(CircleShape).pointerInput(Unit) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            fun updateFrom(pt: Offset) {
                                val cx = size.width * 0.5f; val cy = size.height * 0.5f
                                val r = min(cx, cy).coerceAtLeast(1f)
                                val dx = pt.x - cx; val dy = pt.y - cy
                                val dist = sqrt(dx * dx + dy * dy).coerceAtMost(r)
                                var ang = (atan2(dy, dx) * 180.0 / PI).toFloat()
                                if (ang < 0f) ang += 360f
                                hue = ang; sat = (dist / r).coerceIn(0f, 1f)
                            }
                            updateFrom(down.position)
                            do {
                                val ev = awaitPointerEvent()
                                val ch = ev.changes.firstOrNull { it.pressed } ?: break
                                updateFrom(ch.position); ch.consume()
                            } while (ev.changes.any { it.pressed })
                        }
                    }
                ) {
                    val cx = size.width * 0.5f; val cy = size.height * 0.5f; val r = min(cx, cy)
                    drawCircle(brush = Brush.sweepGradient(colors = listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red), center = Offset(cx, cy)), radius = r, center = Offset(cx, cy))
                    drawCircle(brush = Brush.radialGradient(colors = listOf(Color.White, Color.Transparent), center = Offset(cx, cy), radius = r), radius = r, center = Offset(cx, cy))
                    val selRad = (hue * PI / 180.0).toFloat()
                    val sx = cx + cos(selRad) * sat * r; val sy = cy + sin(selRad) * sat * r
                    drawCircle(Color.White, radius = 9f, center = Offset(sx, sy), style = Stroke(3.5f))
                    drawCircle(Color.Black, radius = 11f, center = Offset(sx, sy), style = Stroke(1.5f))
                }
                Column(Modifier.fillMaxWidth()) {
                    Text("Saturation", color = Color(0xFF94A3B8), fontSize = 10.sp)
                    Slider(value = sat, onValueChange = { sat = it }, valueRange = 0f..1f, colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color(AndroidColor.HSVToColor(floatArrayOf(hue, 1f, 1f)))), modifier = Modifier.height(22.dp))
                }
                Column(Modifier.fillMaxWidth()) {
                    Text("Brightness", color = Color(0xFF94A3B8), fontSize = 10.sp)
                    Slider(value = value, onValueChange = { value = it }, valueRange = 0f..1f, colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color(0xFF2DD4BF)), modifier = Modifier.height(22.dp))
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("CANCEL", color = Color(0xFFCBD5E1), fontWeight = FontWeight.Bold) }
                    Button(onClick = { onConfirm(currentArgb) }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White), modifier = Modifier.weight(1f)) { Text("OK", fontWeight = FontWeight.ExtraBold) }
                }
            }
        }
    }
}
