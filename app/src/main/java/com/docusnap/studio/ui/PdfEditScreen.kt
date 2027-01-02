package com.docusnap.studio.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.LinearGradient
import android.graphics.Paint as AndroidPaint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.geometry.CornerRadius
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
import androidx.compose.ui.platform.LocalDensity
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
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import com.tom_roush.pdfbox.util.Matrix as PdfMatrix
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

// ==================== FONT LIBRARY (22 REAL PDF-STANDARD ENGLISH OFFLINE FONTS) ====================

private enum class FontCategory(val label: String) {
    ALL("All"),
    SANS("Sans"),
    BOLD("Bold"),
    ITALIC("Italic"),
    SERIF("Serif"),
    MONO("Mono")
}

private enum class EditFontFamily(
    val label: String,
    val assetFile: String?,
    val boldAssetFile: String?,
    val categories: Set<FontCategory>,
    val sample: String = "Abc"
) {
    POPPINS_REG("Poppins", "fonts/poppins_regular.ttf", "fonts/poppins_bold.ttf", setOf(FontCategory.SANS), "Abc 123"),
    POPPINS_LIGHT("Pop Light", "fonts/poppins_light.ttf", "fonts/poppins_regular.ttf", setOf(FontCategory.SANS), "Light"),
    POPPINS_MED("Pop Med", "fonts/poppins_medium.ttf", "fonts/poppins_bold.ttf", setOf(FontCategory.SANS), "Medium"),
    POPPINS_SEMI("Pop Semi", "fonts/poppins_semibold.ttf", "fonts/poppins_extrabold.ttf", setOf(FontCategory.SANS, FontCategory.BOLD), "SemiBold"),
    POPPINS_BOLD("Pop Bold", "fonts/poppins_bold.ttf", "fonts/poppins_extrabold.ttf", setOf(FontCategory.BOLD, FontCategory.SANS), "BOLD"),
    POPPINS_EXTRA("Pop Heavy", "fonts/poppins_extrabold.ttf", null, setOf(FontCategory.BOLD), "HEAVY"),
    POPPINS_ITALIC("Pop Italic", "fonts/poppins_italic.ttf", "fonts/poppins_bolditalic.ttf", setOf(FontCategory.ITALIC, FontCategory.SANS), "Italic"),
    POPPINS_BI("Pop B-It", "fonts/poppins_bolditalic.ttf", null, setOf(FontCategory.ITALIC, FontCategory.BOLD), "Bold It"),
    BARLOW_REG("Barlow", "fonts/barlow_regular.ttf", "fonts/barlow_bold.ttf", setOf(FontCategory.SANS), "Helvetica"),
    BARLOW_MED("Bar Med", "fonts/barlow_medium.ttf", "fonts/barlow_bold.ttf", setOf(FontCategory.SANS), "Medium"),
    BARLOW_SEMI("Bar Semi", "fonts/barlow_semibold.ttf", "fonts/barlow_bold.ttf", setOf(FontCategory.SANS, FontCategory.BOLD), "SemiBold"),
    BARLOW_BOLD("Bar Bold", "fonts/barlow_bold.ttf", null, setOf(FontCategory.BOLD, FontCategory.SANS), "BOLD"),
    BARLOW_IT("Bar Italic", "fonts/barlow_italic.ttf", null, setOf(FontCategory.ITALIC, FontCategory.SANS), "Italic"),
    BARLOW_COND("Narrow", "fonts/barlowcond_regular.ttf", "fonts/barlowcond_bold.ttf", setOf(FontCategory.SANS), "Narrow"),
    BARLOW_COND_B("Narrow B", "fonts/barlowcond_bold.ttf", null, setOf(FontCategory.BOLD, FontCategory.SANS), "NARROW"),
    ARIMO_REG("Arial", "fonts/arimo_reg.ttf", "fonts/arimo_bold.ttf", setOf(FontCategory.SANS), "Arial Abc"),
    ARIMO_BOLD("Arial Bold", "fonts/arimo_bold.ttf", null, setOf(FontCategory.BOLD, FontCategory.SANS), "ARIAL"),
    CARLITO_REG("Calibri", "fonts/carlito_reg.ttf", "fonts/carlito_bold.ttf", setOf(FontCategory.SANS), "Calibri"),
    CARLITO_BOLD("Cal Bold", "fonts/carlito_bold.ttf", null, setOf(FontCategory.BOLD, FontCategory.SANS), "CALIBRI"),
    PTSANS("PT Sans", "fonts/ptsans_reg.ttf", null, setOf(FontCategory.SANS), "Body Text"),
    TINOS_REG("Times", "fonts/tinos_reg.ttf", "fonts/tinos_bold.ttf", setOf(FontCategory.SERIF), "Times New"),
    TINOS_BOLD("Times Bold", "fonts/tinos_bold.ttf", null, setOf(FontCategory.SERIF, FontCategory.BOLD), "TIMES"),
    PTSERIF("PT Serif", "fonts/ptserif_reg.ttf", null, setOf(FontCategory.SERIF), "Book Serif"),
    BEBAS("Heading", "fonts/bebas_neue.ttf", null, setOf(FontCategory.BOLD), "TITLE"),
    DM_SERIF("DM Serif", "fonts/dm_serif.ttf", null, setOf(FontCategory.SERIF, FontCategory.BOLD), "Times"),
    PRATA("Prata", "fonts/prata_serif.ttf", null, setOf(FontCategory.SERIF), "Classic"),
    SPACE_MONO("Mono", "fonts/space_mono_reg.ttf", "fonts/space_mono_bold.ttf", setOf(FontCategory.MONO), "0123 Ab"),
    SPACE_MONO_B("Mono Bold", "fonts/space_mono_bold.ttf", null, setOf(FontCategory.MONO, FontCategory.BOLD), "0123 AB"),
    IBM_MONO("Plex Mono", "fonts/ibmplexmono_reg.ttf", "fonts/ibmplexmono_bold.ttf", setOf(FontCategory.MONO), "Receipt"),
    IBM_MONO_B("Plex Bold", "fonts/ibmplexmono_bold.ttf", null, setOf(FontCategory.MONO, FontCategory.BOLD), "TOTAL 99")
}

private object PdfBundledFonts {
    private val baseCache = mutableMapOf<EditFontFamily, Typeface>()
    private val boldCache = mutableMapOf<EditFontFamily, Typeface?>()
    private val composeCache = mutableMapOf<EditFontFamily, FontFamily>()

    private fun loadAsset(ctx: Context, path: String): Typeface? {
        return try {
            Typeface.createFromAsset(ctx.assets, path)
        } catch (_: Exception) {
            null
        }
    }

    private fun firstSystemFile(paths: List<String>): Typeface? {
        for (p in paths) {
            try {
                val f = File(p)
                if (f.exists() && f.canRead()) return Typeface.createFromFile(f)
            } catch (_: Exception) {}
        }
        return null
    }

    fun getBase(ctx: Context, family: EditFontFamily): Typeface {
        baseCache[family]?.let { return it }
        val tf = family.assetFile?.let { loadAsset(ctx, it) }
            ?: firstSystemFile(listOf("/system/fonts/Roboto-Regular.ttf", "/system/fonts/DroidSans.ttf"))
            ?: Typeface.create("sans-serif", Typeface.NORMAL)
        baseCache[family] = tf
        return tf
    }

    fun getBoldFileIfExists(ctx: Context, family: EditFontFamily): Typeface? {
        if (boldCache.containsKey(family)) return boldCache[family]
        val tf = family.boldAssetFile?.let { loadAsset(ctx, it) }
        boldCache[family] = tf
        return tf
    }

    fun getComposeFamily(ctx: Context, family: EditFontFamily): FontFamily {
        composeCache[family]?.let { return it }
        val ff = try {
            FontFamily(getBase(ctx, family))
        } catch (_: Exception) {
            FontFamily.SansSerif
        }
        composeCache[family] = ff
        return ff
    }
}

// ==================== DATA MODELS ====================

private enum class EditTextAlign(val label: String, val androidAlign: Layout.Alignment) {
    LEFT("Left", Layout.Alignment.ALIGN_NORMAL),
    CENTER("Center", Layout.Alignment.ALIGN_CENTER),
    RIGHT("Right", Layout.Alignment.ALIGN_OPPOSITE)
}

private enum class PatchDragHandle { NONE, TL, TR, BR, BL, T, B, L, R, MOVE, ROTATE }

private enum class EditorBarMode { NORMAL, PAGE, TEXT }

private enum class ActiveSubPanel {
    NONE, PAGE_COLOR, FONT, SIZE, WEIGHT, TEXT_COLOR, BG_COLOR, FORMAT, SPACING, NUDGE, LAYERS
}

private enum class ColorTarget { TEXT, BG, PAGE }

private sealed class PageBgStyle {
    data object None : PageBgStyle()
    data class Solid(val argb: Int) : PageBgStyle()
    data class Gradient(val startArgb: Int, val endArgb: Int, val angleDeg: Float = 135f) : PageBgStyle()
}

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
    val textColor: Int = AndroidColor.BLACK,
    val fontSizeSp: Float = 13f,
    val fontFamily: EditFontFamily = EditFontFamily.POPPINS_REG,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isUnderline: Boolean = false,
    val isStrike: Boolean = false,
    val strokeWeight: Float = 0f, // 0 = thin/normal, up to 10 = extra thick/bold
    val align: EditTextAlign = EditTextAlign.LEFT,
    val letterSpacingEm: Float = 0f,
    val lineSpacingMult: Float = 1.08f,
    val rotationDeg: Float = 0f,
    val isLineReplace: Boolean = false,
    val origLineTop: Float? = null,
    val origLineLeft: Float? = null
)

private data class EditorHistoryState(
    val patches: List<PdfTextPatch>,
    val pageBgs: Map<Int, PageBgStyle>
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

// ==================== PAGE COLOR PRESETS (16 SOLID + 14 GRADIENTS = 30 PRESETS!) ====================

private val pageSolidPresets = listOf(
    AndroidColor.WHITE,
    AndroidColor.rgb(248, 250, 252),
    AndroidColor.rgb(254, 249, 195), // soft cream yellow
    AndroidColor.rgb(255, 237, 213), // peach tint
    AndroidColor.rgb(254, 226, 226), // blush pink
    AndroidColor.rgb(243, 232, 255), // soft lavender
    AndroidColor.rgb(219, 234, 254), // sky blue
    AndroidColor.rgb(204, 251, 241), // soft mint
    AndroidColor.rgb(220, 252, 231), // light green
    AndroidColor.rgb(253, 224, 71),  // bright yellow
    AndroidColor.rgb(251, 191, 36),  // warm amber
    AndroidColor.rgb(251, 146, 60),  // orange
    AndroidColor.rgb(244, 114, 182), // vibrant pink
    AndroidColor.rgb(192, 132, 252), // violet
    AndroidColor.rgb(96, 165, 250),  // vivid blue
    AndroidColor.rgb(45, 212, 191)   // teal
)

private val pageGradientPresets = listOf(
    PageBgStyle.Gradient(AndroidColor.rgb(254, 249, 195), AndroidColor.rgb(249, 168, 212), 135f), // Lemon -> Pink
    PageBgStyle.Gradient(AndroidColor.rgb(253, 224, 71), AndroidColor.rgb(251, 146, 60), 135f),  // Sun -> Orange
    PageBgStyle.Gradient(AndroidColor.rgb(251, 146, 60), AndroidColor.rgb(244, 114, 182), 135f), // Sunset
    PageBgStyle.Gradient(AndroidColor.rgb(167, 243, 208), AndroidColor.rgb(96, 165, 250), 135f), // Mint -> Sky
    PageBgStyle.Gradient(AndroidColor.rgb(196, 181, 253), AndroidColor.rgb(251, 207, 232), 135f),// Lavender -> Rose
    PageBgStyle.Gradient(AndroidColor.rgb(186, 230, 253), AndroidColor.rgb(221, 214, 254), 135f),// Cloud Blue -> Lilac
    PageBgStyle.Gradient(AndroidColor.rgb(153, 246, 228), AndroidColor.rgb(254, 240, 138), 135f),// Aqua -> Butter
    PageBgStyle.Gradient(AndroidColor.rgb(254, 215, 170), AndroidColor.rgb(254, 202, 202), 135f),// Peach -> Coral
    PageBgStyle.Gradient(AndroidColor.rgb(74, 222, 128), AndroidColor.rgb(56, 189, 248), 135f),  // Fresh Green -> Cyan
    PageBgStyle.Gradient(AndroidColor.rgb(192, 132, 252), AndroidColor.rgb(244, 114, 182), 135f),// Purple -> Pink
    PageBgStyle.Gradient(AndroidColor.rgb(245, 245, 244), AndroidColor.rgb(214, 211, 209), 180f),// Soft Paper Gray
    PageBgStyle.Gradient(AndroidColor.rgb(255, 251, 235), AndroidColor.rgb(253, 230, 138), 180f),// Vintage Parchment
    PageBgStyle.Gradient(AndroidColor.rgb(224, 242, 254), AndroidColor.rgb(125, 211, 252), 135f),// Ice Ocean
    PageBgStyle.Gradient(AndroidColor.rgb(252, 231, 243), AndroidColor.rgb(216, 180, 254), 135f) // Blossom
)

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

// ==================== MULTIPLY PAGE BG ENGINE (Text stays 100% crisp!) ====================

private fun applyPageBgMultiply(src: Bitmap, bg: PageBgStyle): Bitmap {
    if (bg is PageBgStyle.None) return src
    val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
    val cv = AndroidCanvas(out)
    cv.drawBitmap(src, 0f, 0f, null)
    val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
        when (bg) {
            is PageBgStyle.Solid -> color = bg.argb
            is PageBgStyle.Gradient -> {
                val rad = (bg.angleDeg * PI / 180.0)
                val cx = src.width * 0.5f; val cy = src.height * 0.5f
                val half = sqrt((src.width * src.width + src.height * src.height).toDouble()).toFloat() * 0.45f
                val dx = (cos(rad) * half).toFloat()
                val dy = (sin(rad) * half).toFloat()
                shader = LinearGradient(cx - dx, cy - dy, cx + dx, cy + dy, bg.startArgb, bg.endArgb, Shader.TileMode.CLAMP)
            }
            PageBgStyle.None -> {}
        }
    }
    cv.drawRect(0f, 0f, src.width.toFloat(), src.height.toFloat(), paint)
    return out
}

// ==================== COLOR HELPERS ====================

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
    for (i in 0..8) { val px = x0 + ((x1 - x0) * i / 8); grab(px, y0 - pad); grab(px, y1 + pad) }
    for (i in 0..6) { val py = y0 + ((y1 - y0) * i / 6); grab(x0 - pad, py); grab(x1 + pad, py) }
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
    for (ix in 0..4) for (iy in 0..4) {
        val c = bmp.getPixel((x0 + ((x1 - x0) * ix / 4)).coerceIn(0, w - 1), (y0 + ((y1 - y0) * iy / 4)).coerceIn(0, h - 1))
        rs.add((c shr 16) and 0xFF); gs.add((c shr 8) and 0xFF); bs.add(c and 0xFF)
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
    val hsv = FloatArray(3); AndroidColor.colorToHSV(bgArgb, hsv)
    val hue = hsv[0]; val sat = hsv[1]
    return if (lum > 0.55f) {
        val isPurple = sat > 0.2f && hue in 250f..315f
        val isTeal = sat > 0.2f && hue in 145f..215f
        when {
            isPurple -> Color(0xFF0F766E) to Color(0xFFB91C1C)
            isTeal -> Color(0xFF7C3AED) to Color(0xFFB91C1C)
            else -> Color(0xFF7C3AED) to Color(0xFF0F766E)
        }
    } else {
        Color(0xFFFDE047) to Color(0xFF2DD4BF)
    }
}

private fun toHexString(argb: Int): String = String.format(Locale.US, "#%06X", argb and 0xFFFFFF)

private fun parseHexColor(input: String): Int? {
    val clean = input.trim().removePrefix("#")
    if (clean.length != 6) return null
    return try { (0xFF shl 24) or (clean.toLong(16).toInt() and 0xFFFFFF) } catch (_: Exception) { null }
}

private fun applyTextCase(src: String, mode: Int): String = when (mode % 4) {
    1 -> src.uppercase(Locale.getDefault())
    2 -> src.lowercase(Locale.getDefault())
    3 -> src.split(" ").joinToString(" ") { w ->
        if (w.isEmpty()) w else w.replaceFirstChar { it.uppercase(Locale.getDefault()) }
    }
    else -> src
}

/**
 * Detects whether a tapped existing PDF line is Bold/Heavy by sampling dark-ink density
 * inside its bounding box. Works offline for both digital and scanned PDFs!
 */
private fun detectLineBoldness(bmp: Bitmap, l: Float, t: Float, r: Float, b: Float): Boolean {
    val w = bmp.width; val h = bmp.height
    if (w < 16 || h < 16) return false
    val x0 = (l * w).roundToInt().coerceIn(0, w - 1)
    val y0 = (t * h).roundToInt().coerceIn(0, h - 1)
    val x1 = (r * w).roundToInt().coerceIn(x0 + 1, w - 1)
    val y1 = (b * h).roundToInt().coerceIn(y0 + 1, h - 1)
    var dark = 0
    var total = 0
    val stepX = ((x1 - x0) / 80).coerceAtLeast(1)
    val stepY = ((y1 - y0) / 14).coerceAtLeast(1)
    var y = y0
    while (y <= y1) {
        var x = x0
        while (x <= x1) {
            val c = bmp.getPixel(x, y)
            val lum = (0.299 * ((c shr 16) and 0xFF) + 0.587 * ((c shr 8) and 0xFF) + 0.114 * (c and 0xFF))
            if (lum < 140.0) dark++
            total++
            x += stepX
        }
        y += stepY
    }
    if (total == 0) return false
    return (dark.toFloat() / total.toFloat()) >= 0.21f
}

// ==================== AUTO-SHRINK HIGH-DPI OVERLAY RENDERER ====================

private fun renderPatchOverlayBitmap(
    ctx: Context,
    patch: PdfTextPatch,
    targetW: Int,
    targetH: Int,
    pageHeightPx: Float
): Bitmap {
    val w = targetW.coerceAtLeast(24)
    val h = targetH.coerceAtLeast(16)
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val cv = AndroidCanvas(bmp)
    if (patch.useBgPatch) cv.drawColor(patch.bgColor)
    if (patch.text.isNotEmpty()) {
        val padX = (w * 0.025f).coerceIn(2f, 18f)
        val padY = (h * 0.04f).coerceIn(1f, 12f)
        val usableW = (w - padX * 2f).roundToInt().coerceAtLeast(12)
        val usableH = (h - padY * 2f).coerceAtLeast(10f)

        val boldTf = if (patch.isBold) PdfBundledFonts.getBoldFileIfExists(ctx, patch.fontFamily) else null
        val chosenTf = boldTf ?: PdfBundledFonts.getBase(ctx, patch.fontFamily)

        val tp = TextPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.SUBPIXEL_TEXT_FLAG).apply {
            color = patch.textColor
            typeface = chosenTf
            isFakeBoldText = patch.isBold && boldTf == null
            textSkewX = if (patch.isItalic) -0.22f else 0f
            isUnderlineText = patch.isUnderline
            isStrikeThruText = patch.isStrike
            letterSpacing = patch.letterSpacingEm
            if (patch.strokeWeight > 0.05f) {
                style = AndroidPaint.Style.FILL_AND_STROKE
                strokeJoin = AndroidPaint.Join.ROUND
                strokeCap = AndroidPaint.Cap.ROUND
            } else {
                style = AndroidPaint.Style.FILL
            }
        }

        val maxSize = ((patch.fontSizeSp / 842f) * pageHeightPx.coerceAtLeast(200f)).coerceIn(6f, h * 0.92f)
        tp.textSize = maxSize
        if (patch.strokeWeight > 0.05f) tp.strokeWidth = (patch.strokeWeight / 100f) * maxSize
        var layout = StaticLayout.Builder.obtain(patch.text, 0, patch.text.length, tp, usableW)
            .setAlignment(patch.align.androidAlign)
            .setLineSpacing(0f, patch.lineSpacingMult)
            .setIncludePad(false)
            .build()

        if (layout.height > usableH) {
            var lo = 5f; var hi = maxSize
            for (i in 0..8) {
                val mid = (lo + hi) * 0.5f
                tp.textSize = mid
                if (patch.strokeWeight > 0.05f) tp.strokeWidth = (patch.strokeWeight / 100f) * mid
                val test = StaticLayout.Builder.obtain(patch.text, 0, patch.text.length, tp, usableW)
                    .setAlignment(patch.align.androidAlign)
                    .setLineSpacing(0f, patch.lineSpacingMult)
                    .setIncludePad(false)
                    .build()
                if (test.height <= usableH) { layout = test; lo = mid } else { hi = mid }
            }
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

private fun sampleGradientColorAt(bg: PageBgStyle.Gradient, nx: Float, ny: Float, aspect: Float = 0.707f): Int {
    val w = aspect.coerceAtLeast(0.2f)
    val h = 1f
    val rad = bg.angleDeg * PI / 180.0
    val cx = w * 0.5f
    val cy = h * 0.5f
    val half = sqrt((w * w + h * h).toDouble()).toFloat() * 0.45f
    val dx = (cos(rad) * half).toFloat()
    val dy = (sin(rad) * half).toFloat()
    val px = nx * w
    val py = ny * h
    val vx = 2f * dx
    val vy = 2f * dy
    val denom = (vx * vx + vy * vy).coerceAtLeast(0.0001f)
    val t = (((px - (cx - dx)) * vx + (py - (cy - dy)) * vy) / denom).coerceIn(0f, 1f)
    val sr = (bg.startArgb shr 16) and 0xFF
    val sg = (bg.startArgb shr 8) and 0xFF
    val sb = bg.startArgb and 0xFF
    val er = (bg.endArgb shr 16) and 0xFF
    val eg = (bg.endArgb shr 8) and 0xFF
    val eb = bg.endArgb and 0xFF
    return AndroidColor.rgb(
        (sr + (er - sr) * t).roundToInt().coerceIn(0, 255),
        (sg + (eg - sg) * t).roundToInt().coerceIn(0, 255),
        (sb + (eb - sb) * t).roundToInt().coerceIn(0, 255)
    )
}

private fun mergeOcrAndVectorLines(
    ocrLines: List<DetectedPdfLine>,
    vectorLines: List<DetectedPdfLine>
): List<DetectedPdfLine> {
    if (ocrLines.isEmpty()) return vectorLines
    if (vectorLines.isEmpty()) return ocrLines
    val merged = ocrLines.toMutableList()
    for (v in vectorLines) {
        val vH = (v.bottom - v.top).coerceAtLeast(0.001f)
        val overlapsAny = ocrLines.any { o ->
            val oH = (o.bottom - o.top).coerceAtLeast(0.001f)
            val ix = (minOf(o.right, v.right) - maxOf(o.left, v.left)).coerceAtLeast(0f)
            val iy = (minOf(o.bottom, v.bottom) - maxOf(o.top, v.top)).coerceAtLeast(0f)
            if (ix <= 0f || iy <= 0f) return@any false
            val vOverlap = iy / minOf(oH, vH)
            val oW = (o.right - o.left).coerceAtLeast(0.001f)
            val vW = (v.right - v.left).coerceAtLeast(0.001f)
            val hOverlap = ix / minOf(oW, vW)
            vOverlap > 0.45f && hOverlap > 0.25f
        }
        if (!overlapsAny) merged.add(v)
    }
    return merged
}

private fun measureNeededHeightNorm(ctx: Context, p: PdfTextPatch, fontSizeSp: Float): Float {
    val refPageW = 595f
    val refPageH = 842f
    val boxW = ((p.right - p.left) * refPageW).coerceAtLeast(24f)
    val padX = (boxW * 0.025f).coerceIn(1f, 8f)
    val usableW = (boxW - padX * 2f).roundToInt().coerceAtLeast(12)
    val boldTf = if (p.isBold) PdfBundledFonts.getBoldFileIfExists(ctx, p.fontFamily) else null
    val tp = TextPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        typeface = boldTf ?: PdfBundledFonts.getBase(ctx, p.fontFamily)
        isFakeBoldText = p.isBold && boldTf == null
        textSkewX = if (p.isItalic) -0.22f else 0f
        letterSpacing = p.letterSpacingEm
        textSize = fontSizeSp
    }
    val txt = p.text.ifEmpty { "A" }
    val layout = StaticLayout.Builder.obtain(txt, 0, txt.length, tp, usableW)
        .setAlignment(p.align.androidAlign)
        .setLineSpacing(0f, p.lineSpacingMult)
        .setIncludePad(false)
        .build()
    val padY = (fontSizeSp * 0.22f).coerceIn(2f, 10f)
    return ((layout.height + padY * 2f) / refPageH).coerceIn(0.018f, 0.72f)
}

private fun renderTintedPageSafely(src: File, pageIndex: Int, bgStyle: PageBgStyle): Bitmap? {
    val attempts = intArrayOf(2480, 1600, 1100)
    for (maxSide in attempts) {
        var base: Bitmap? = null
        try {
            base = PdfToolHelper.renderPage(src, pageIndex, maxSide = maxSide, forPrint = true) ?: return null
            val tinted = applyPageBgMultiply(base, bgStyle)
            if (tinted !== base && !base.isRecycled) base.recycle()
            return tinted
        } catch (_: OutOfMemoryError) {
            if (base != null && !base.isRecycled) base.recycle()
            System.gc()
        }
    }
    return null
}

private fun pageRotationToUprightMatrix(rotation: Int, pw: Float, ph: Float, lx: Float, ly: Float): PdfMatrix {
    val r = ((rotation % 360) + 360) % 360
    return when (r) {
        90 -> PdfMatrix(0f, 1f, -1f, 0f, lx + pw, ly)
        180 -> PdfMatrix(-1f, 0f, 0f, -1f, lx + pw, ly + ph)
        270 -> PdfMatrix(0f, -1f, 1f, 0f, lx, ly + ph)
        else -> PdfMatrix(1f, 0f, 0f, 1f, lx, ly)
    }
}

/**
 * Draws a patch as 100% pure vector PDF graphics + subsetted TrueType font so edited text
 * stays razor sharp at ANY zoom level (matching native PDF glyphs).
 * Returns false only when the text contains characters missing in the chosen TTF font
 * (e.g. Hindi Devanagari or emoji), letting the caller fall back to a 600 DPI lossless bitmap.
 */
private fun drawVectorTextPatch(
    ctx: Context,
    doc: PDDocument,
    cs: PDPageContentStream,
    fontCache: MutableMap<String, PDType0Font?>,
    p: PdfTextPatch,
    xPt: Float,
    yPt: Float,
    wPt: Float,
    hPt: Float,
    pageHPt: Float
): Boolean {
    val cleanText = p.text.replace("\r", "").replace("\t", "    ")

    // Resolve & cache subsetted TTF font if text is present
    var pdFont: PDType0Font? = null
    var usedBoldAsset = false
    if (cleanText.isNotEmpty()) {
        val boldPath = if (p.isBold) p.fontFamily.boldAssetFile else null
        val assetPath = boldPath ?: p.fontFamily.assetFile ?: return false
        usedBoldAsset = boldPath != null
        pdFont = if (fontCache.containsKey(assetPath)) {
            fontCache[assetPath]
        } else {
            val loaded = try {
                ctx.assets.open(assetPath).use { PDType0Font.load(doc, it, true) }
            } catch (_: Exception) {
                null
            }
            fontCache[assetPath] = loaded
            loaded
        } ?: return false

        // Verify every visible character is supported by this TTF font
        for (ch in cleanText) {
            if (ch == '\n') continue
            try {
                pdFont.encode(ch.toString())
            } catch (_: Exception) {
                return false
            }
        }
    }

    cs.saveGraphicsState()
    if (p.rotationDeg != 0f) {
        val cx = xPt + wPt * 0.5f
        val cy = yPt + hPt * 0.5f
        val rad = (-p.rotationDeg * PI / 180.0).toFloat()
        val m = PdfMatrix.getTranslateInstance(cx, cy)
        m.concatenate(PdfMatrix.getRotateInstance(rad.toDouble(), 0f, 0f))
        m.concatenate(PdfMatrix.getTranslateInstance(-cx, -cy))
        cs.transform(m)
    }

    if (p.useBgPatch) {
        val br = (p.bgColor shr 16) and 0xFF
        val bg = (p.bgColor shr 8) and 0xFF
        val bb = p.bgColor and 0xFF
        cs.setNonStrokingColor(br, bg, bb)
        cs.addRect(xPt, yPt, wPt, hPt)
        cs.fill()
    }

    if (cleanText.isNotEmpty() && pdFont != null) {
        val activeFont = pdFont
        val padX = (wPt * 0.025f).coerceIn(0.6f, 6f)
        val padY = (hPt * 0.04f).coerceIn(0.4f, 4f)
        val usableW = (wPt - padX * 2f).coerceAtLeast(4f)
        val usableH = (hPt - padY * 2f).coerceAtLeast(4f)

        val ascentRatio = ((activeFont.fontDescriptor?.ascent ?: 800f) / 1000f).coerceIn(0.65f, 1.05f)
        val descentRatio = (abs(activeFont.fontDescriptor?.descent ?: -200f) / 1000f).coerceIn(0.12f, 0.42f)

        fun lineWidthPt(line: String, sizePt: Float): Float {
            if (line.isEmpty()) return 0f
            val glyphW = try {
                (activeFont.getStringWidth(line) / 1000f) * sizePt
            } catch (_: Exception) {
                0f
            }
            val extraCharSpace = (line.length - 1).coerceAtLeast(0) * (p.letterSpacingEm * sizePt)
            return (glyphW + extraCharSpace).coerceAtLeast(0f)
        }

        fun wrapText(sizePt: Float): List<String> {
            val out = mutableListOf<String>()
            val paragraphs = cleanText.split('\n')
            for (para in paragraphs) {
                if (para.isEmpty()) { out.add(""); continue }
                val words = para.split(' ')
                var current = ""
                for (word in words) {
                    val candidate = if (current.isEmpty()) word else "$current $word"
                    if (lineWidthPt(candidate, sizePt) <= usableW) {
                        current = candidate
                    } else {
                        if (current.isNotEmpty()) { out.add(current); current = "" }
                        if (lineWidthPt(word, sizePt) <= usableW) {
                            current = word
                        } else {
                            // Split extra-long single word by characters so it stays inside the box
                            var chunk = ""
                            for (ch in word) {
                                val next = chunk + ch
                                if (chunk.isNotEmpty() && lineWidthPt(next, sizePt) > usableW) {
                                    out.add(chunk)
                                    chunk = ch.toString()
                                } else {
                                    chunk = next
                                }
                            }
                            current = chunk
                        }
                    }
                }
                if (current.isNotEmpty() || para.isEmpty()) out.add(current)
            }
            return if (out.isEmpty()) listOf("") else out
        }

        fun blockHeightPt(lineCount: Int, sizePt: Float): Float {
            val singleH = sizePt * (ascentRatio + descentRatio)
            val stepH = singleH * p.lineSpacingMult
            return singleH + (lineCount - 1).coerceAtLeast(0) * stepH
        }

        val maxSizePt = ((p.fontSizeSp / 842f) * pageHPt.coerceAtLeast(200f)).coerceIn(3f, hPt * 0.92f)
        var chosenSize = maxSizePt
        var lines = wrapText(chosenSize)
        if (blockHeightPt(lines.size, chosenSize) > usableH) {
            var lo = 2.5f
            var hi = maxSizePt
            for (i in 0..9) {
                val mid = (lo + hi) * 0.5f
                val testLines = wrapText(mid)
                if (blockHeightPt(testLines.size, mid) <= usableH) {
                    chosenSize = mid
                    lines = testLines
                    lo = mid
                } else {
                    hi = mid
                }
            }
        }

        val tr = (p.textColor shr 16) and 0xFF
        val tg = (p.textColor shr 8) and 0xFF
        val tb = p.textColor and 0xFF
        cs.setNonStrokingColor(tr, tg, tb)

        val useStroke = p.strokeWeight > 0.05f || (p.isBold && !usedBoldAsset)
        if (useStroke) {
            val swPt = if (p.strokeWeight > 0.05f) (p.strokeWeight / 100f) * chosenSize else chosenSize * 0.032f
            cs.setRenderingMode(RenderingMode.FILL_STROKE)
            cs.setStrokingColor(tr, tg, tb)
            cs.setLineWidth(swPt)
            cs.setLineJoinStyle(1)
            cs.setLineCapStyle(1)
        } else {
            cs.setRenderingMode(RenderingMode.FILL)
        }

        val singleH = chosenSize * (ascentRatio + descentRatio)
        val lineStep = singleH * p.lineSpacingMult
        val totalH = singleH + (lines.size - 1).coerceAtLeast(0) * lineStep
        val blockTopY = yPt + hPt - ((hPt - totalH) * 0.5f).coerceAtLeast(padY)
        val skew = if (p.isItalic) 0.21f else 0f
        val linePositions = mutableListOf<Triple<Float, Float, Float>>() // (lineX, baselineY, lineW)

        cs.beginText()
        cs.setFont(activeFont, chosenSize)
        cs.setCharacterSpacing(p.letterSpacingEm * chosenSize)
        lines.forEachIndexed { idx, line ->
            val lw = lineWidthPt(line, chosenSize)
            val lineX = when (p.align) {
                EditTextAlign.LEFT -> xPt + padX
                EditTextAlign.CENTER -> xPt + padX + (usableW - lw) * 0.5f
                EditTextAlign.RIGHT -> xPt + padX + (usableW - lw)
            }
            val baselineY = blockTopY - chosenSize * ascentRatio - idx * lineStep
            cs.setTextMatrix(PdfMatrix(1f, 0f, skew, 1f, lineX, baselineY))
            if (line.isNotEmpty()) cs.showText(line)
            linePositions.add(Triple(lineX, baselineY, lw))
        }
        cs.endText()

        // Vector underline / strikethrough lines
        if (p.isUnderline || p.isStrike) {
            cs.setStrokingColor(tr, tg, tb)
            cs.setLineWidth((chosenSize * 0.065f).coerceAtLeast(0.4f))
            linePositions.forEach { (lx, by, lw) ->
                if (lw <= 0f) return@forEach
                if (p.isUnderline) {
                    val uy = by - chosenSize * 0.12f
                    cs.moveTo(lx, uy); cs.lineTo(lx + lw, uy); cs.stroke()
                }
                if (p.isStrike) {
                    val sy = by + chosenSize * 0.28f
                    cs.moveTo(lx, sy); cs.lineTo(lx + lw, sy); cs.stroke()
                }
            }
        }
    }

    cs.restoreGraphicsState()
    return true
}

// ==================== MAIN COMPOSABLE ====================

@Composable
fun PdfEditScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    var readyFile by remember { mutableStateOf<File?>(null) }
    var fileName by remember { mutableStateOf("") }
    var pageCount by remember { mutableIntStateOf(0) }
    var pageIdx by remember { mutableIntStateOf(0) }
    var rawPageBmp by remember { mutableStateOf<Bitmap?>(null) }

    // Page Backgrounds (Solid & Gradient with MULTIPLY blend — keeps text razor sharp!)
    val pageBgs = remember { mutableStateMapOf<Int, PageBgStyle>() }
    val currentPageBg = pageBgs[pageIdx] ?: PageBgStyle.None
    val displayPageBmp = remember(rawPageBmp, currentPageBg) {
        val raw = rawPageBmp ?: return@remember null
        if (currentPageBg is PageBgStyle.None) raw else {
            try {
                applyPageBgMultiply(raw, currentPageBg)
            } catch (_: OutOfMemoryError) {
                System.gc()
                raw
            }
        }
    }
    DisposableEffect(displayPageBmp, rawPageBmp) {
        val created = displayPageBmp
        val orig = rawPageBmp
        onDispose {
            if (created != null && created !== orig && !created.isRecycled) {
                created.recycle()
            }
        }
    }

    // Edits & Undo/Redo (tracks BOTH patches AND page background colors!)
    val patches = remember { mutableStateListOf<PdfTextPatch>() }
    val undoStack = remember { mutableStateListOf<EditorHistoryState>() }
    val redoStack = remember { mutableStateListOf<EditorHistoryState>() }
    var selectedId by remember { mutableStateOf<Long?>(null) }
    var selectedLine by remember { mutableStateOf<DetectedPdfLine?>(null) }
    var pageSelected by remember { mutableStateOf(false) }
    var nextPatchId by remember { mutableLongStateOf(1L) }

    val detectedLinesMap = remember { mutableStateMapOf<Int, List<DetectedPdfLine>>() }

    val overlayCache = remember {
        object : LinkedHashMap<String, Bitmap>(48, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Bitmap>?): Boolean {
                // Avoid calling recycle() during Canvas draw frame; GC reclaims evicted bitmaps safely.
                return size > 48
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            overlayCache.clear()
        }
    }

    // Live UI state
    var subPanel by remember { mutableStateOf(ActiveSubPanel.NONE) }
    var showPlusMenu by remember { mutableStateOf(false) }
    var showTextEditor by remember { mutableStateOf(false) }
    var editingLineForDialog by remember { mutableStateOf<DetectedPdfLine?>(null) }
    var showColorWheelFor by remember { mutableStateOf<ColorTarget?>(null) }
    var colorRevertSnapshot by remember { mutableStateOf<Int?>(null) }
    var bgUsePatchRevertSnapshot by remember { mutableStateOf<Boolean?>(null) }
    var stripStartState by remember { mutableStateOf<EditorHistoryState?>(null) }
    var eyedropperTarget by remember { mutableStateOf<ColorTarget?>(null) }

    // Resize live badge & canvas layout tracking
    var resizingBadge by remember { mutableStateOf<Pair<Offset, String>?>(null) }
    var canvasWidthPx by remember { mutableFloatStateOf(1080f) }
    var canvasHeightPx by remember { mutableFloatStateOf(1400f) }

    // Security & dialogs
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

    val barMode = when {
        selectedPatch != null || selectedLine != null -> EditorBarMode.TEXT
        pageSelected -> EditorBarMode.PAGE
        else -> EditorBarMode.NORMAL
    }

    fun snapshotState() = EditorHistoryState(patches.toList(), pageBgs.toMap())

    fun pushUndo() {
        if (undoStack.size >= 30) undoStack.removeAt(0)
        undoStack.add(snapshotState())
        redoStack.clear()
    }

    fun setPageBgWithSync(newBg: PageBgStyle) {
        val current = pageBgs[pageIdx] ?: PageBgStyle.None
        if (current == newBg) return
        pushUndo()
        if (newBg is PageBgStyle.None) pageBgs.remove(pageIdx) else pageBgs[pageIdx] = newBg
        val raw = rawPageBmp
        val aspect = if (raw != null && raw.height > 0) raw.width.toFloat() / raw.height.toFloat() else 0.707f
        for (i in patches.indices) {
            val p = patches[i]
            if (p.pageIndex == pageIdx && p.isLineReplace && p.useBgPatch) {
                val syncedBg = when (newBg) {
                    is PageBgStyle.None -> if (raw != null) {
                        sampleSurroundingBgColor(raw, p.left, p.top, p.right, p.bottom)
                    } else AndroidColor.WHITE
                    is PageBgStyle.Solid -> newBg.argb
                    is PageBgStyle.Gradient -> sampleGradientColorAt(
                        newBg,
                        (p.left + p.right) * 0.5f,
                        (p.top + p.bottom) * 0.5f,
                        aspect
                    )
                }
                patches[i] = p.copy(bgColor = syncedBg)
            }
        }
    }

    fun updateSelected(transform: (PdfTextPatch) -> PdfTextPatch) {
        val sid = selectedId ?: return
        val idx = patches.indexOfFirst { it.id == sid }
        if (idx >= 0) patches[idx] = transform(patches[idx])
    }

    fun addNewBox(initialText: String, openEditor: Boolean, useBg: Boolean = false) {
        val bmp = displayPageBmp ?: return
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
        pageSelected = false
        subPanel = ActiveSubPanel.NONE
        EprintHaptics.tick(view)
        if (openEditor) {
            editingLineForDialog = null
            showTextEditor = true
        }
    }

    fun openEditForSelection() {
        when {
            selectedLine != null -> {
                editingLineForDialog = selectedLine
                showTextEditor = true
            }
            selectedPatch != null -> {
                editingLineForDialog = null
                showTextEditor = true
            }
            else -> addNewBox("", openEditor = true, useBg = false)
        }
        EprintHaptics.tick(view)
    }

    fun detectLinesForPage(file: File, idx: Int, bmp: Bitmap) {
        if (detectedLinesMap.containsKey(idx)) return
        scope.launch(Dispatchers.IO) {
            val ocrLines = scanBitmapOcrLines(bmp, idx)
            val vectorLines = extractVectorPdfLines(file, idx)
            // Merge OCR + non-overlapping vector lines so mixed Hindi/Devanagari + English PDFs work seamlessly
            val result = mergeOcrAndVectorLines(ocrLines, vectorLines)
            withContext(Dispatchers.Main) { detectedLinesMap[idx] = result }
        }
    }

    fun loadPage(file: File, idx: Int) {
        isBusy = true
        busyLabel = "Loading page ${idx + 1}..."
        scope.launch(Dispatchers.IO) {
            val bmp = PdfToolHelper.renderPage(file, idx, maxSide = 1600, forPrint = true)
            withContext(Dispatchers.Main) {
                if (bmp != null) {
                    rawPageBmp = bmp
                    pageIdx = idx
                    selectedId = null
                    selectedLine = null
                    pageSelected = false
                    subPanel = ActiveSubPanel.NONE
                    eyedropperTarget = null
                    zoom = 1f; pan = Offset.Zero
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
                        isBusy = false; showUnlockDialog = false; lockedTempFile = null; blockedGovIdReason = govHit
                    }
                    return@launch
                }
                val bmp = PdfToolHelper.renderPage(unlocked, 0, maxSide = 1600, forPrint = true)
                withContext(Dispatchers.Main) {
                    val prevReady = readyFile
                    val prevLocked = lockedTempFile
                    if (prevReady != null && prevReady != unlocked) {
                        try { prevReady.delete() } catch (_: Exception) {}
                    }
                    if (prevLocked != null && prevLocked != unlocked) {
                        try { prevLocked.delete() } catch (_: Exception) {}
                    }
                    readyFile = unlocked; fileName = name; pageCount = count; pageIdx = 0
                    rawPageBmp = bmp
                    pageBgs.clear()
                    patches.clear(); undoStack.clear(); redoStack.clear(); detectedLinesMap.clear()
                    overlayCache.clear()
                    selectedId = null; selectedLine = null; pageSelected = false
                    subPanel = ActiveSubPanel.NONE; eyedropperTarget = null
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
                try { file.delete() } catch (_: Exception) {}
                withContext(Dispatchers.Main) {
                    isBusy = false; showUnlockDialog = false; lockedTempFile = null; EprintNotifier.notifyError("Cannot open PDF")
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
        val snapPatches = patches.toList()
        val snapBgs = pageBgs.toMap()
        PDFBoxResourceLoader.init(ctx.applicationContext)
        val out = File(ctx.cacheDir, "Edited_PDF_${System.nanoTime()}.pdf")
        try {
            PDDocument.load(src).use { doc ->
                val fontCache = mutableMapOf<String, PDType0Font?>()
                for (pIdx in 0 until doc.numberOfPages) {
                    val bgStyle = snapBgs[pIdx] ?: PageBgStyle.None
                    val pList = snapPatches.filter { it.pageIndex == pIdx }
                    if (bgStyle is PageBgStyle.None && pList.isEmpty()) continue

                    val page = doc.getPage(pIdx)
                    val mb = page.cropBox ?: page.mediaBox
                    val rawW = mb.width
                    val rawH = mb.height
                    val rawLx = mb.lowerLeftX
                    val rawLy = mb.lowerLeftY
                    val origRot = ((page.rotation % 360) + 360) % 360

                    var curW = rawW
                    var curH = rawH
                    var curLx = rawLx
                    var curLy = rawLy
                    var appliedUprightOverwrite = false

                    // If page background solid/gradient applied -> multiply full page bitmap (OOM-safe retry!)
                    if (bgStyle !is PageBgStyle.None) {
                        val tinted = renderTintedPageSafely(src, pIdx, bgStyle)
                        if (tinted != null) {
                            try {
                                if (origRot != 0) {
                                    if (origRot % 180 != 0) {
                                        val tmp = curW; curW = curH; curH = tmp
                                    }
                                    curLx = 0f; curLy = 0f
                                    val rect = PDRectangle(curW, curH)
                                    page.mediaBox = rect
                                    page.cropBox = rect
                                    page.rotation = 0
                                }
                                appliedUprightOverwrite = true
                                val pdPageImg = LosslessFactory.createFromImage(doc, tinted)
                                PDPageContentStream(doc, page, PDPageContentStream.AppendMode.OVERWRITE, true, true).use { cs ->
                                    cs.drawImage(pdPageImg, curLx, curLy, curW, curH)
                                }
                            } finally {
                                if (!tinted.isRecycled) tinted.recycle()
                            }
                        }
                    }

                    if (pList.isEmpty()) continue

                    // Visual upright dimensions & transform matrix (preserves native rotated PDFs cleanly!)
                    val needRotMatrix = !appliedUprightOverwrite && origRot != 0
                    val visW = if (needRotMatrix && origRot % 180 != 0) rawH else curW
                    val visH = if (needRotMatrix && origRot % 180 != 0) rawW else curH
                    val baseLx = if (needRotMatrix) 0f else curLx
                    val baseLy = if (needRotMatrix) 0f else curLy

                    PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                        if (needRotMatrix) {
                            cs.saveGraphicsState()
                            cs.transform(pageRotationToUprightMatrix(origRot, rawW, rawH, rawLx, rawLy))
                        }

                        // Draw each patch as PURE VECTOR PDF TEXT (sharp at infinite zoom!),
                        // falling back to ultra-sharp 600 DPI lossless bitmap only for unsupported scripts (e.g. Hindi/emoji).
                        val fallbackScalePx = 600f / 72f
                        pList.forEach { p ->
                            val xPt = baseLx + visW * p.left
                            val wPt = visW * (p.right - p.left)
                            val hPt = visH * (p.bottom - p.top)
                            val yPt = baseLy + visH * (1f - p.bottom)

                            val drewVector = drawVectorTextPatch(
                                ctx = ctx,
                                doc = doc,
                                cs = cs,
                                fontCache = fontCache,
                                p = p,
                                xPt = xPt,
                                yPt = yPt,
                                wPt = wPt,
                                hPt = hPt,
                                pageHPt = visH
                            )
                            if (!drewVector) {
                                val ovW = (wPt * fallbackScalePx).roundToInt().coerceIn(24, 3200)
                                val ovH = (hPt * fallbackScalePx).roundToInt().coerceIn(16, 3200)
                                val ovBmp = renderPatchOverlayBitmap(
                                    ctx, p, ovW, ovH, visH * fallbackScalePx
                                )
                                try {
                                    val pdImg = LosslessFactory.createFromImage(doc, ovBmp)
                                    if (p.rotationDeg != 0f) {
                                        val cx = xPt + wPt * 0.5f; val cy = yPt + hPt * 0.5f
                                        val rad = (-p.rotationDeg * PI / 180.0).toFloat()
                                        val m = PdfMatrix.getTranslateInstance(cx, cy)
                                        m.concatenate(PdfMatrix.getRotateInstance(rad.toDouble(), 0f, 0f))
                                        m.concatenate(PdfMatrix.getTranslateInstance(-cx, -cy))
                                        cs.saveGraphicsState(); cs.transform(m)
                                        cs.drawImage(pdImg, xPt, yPt, wPt, hPt)
                                        cs.restoreGraphicsState()
                                    } else {
                                        cs.drawImage(pdImg, xPt, yPt, wPt, hPt)
                                    }
                                } finally {
                                    if (!ovBmp.isRecycled) ovBmp.recycle()
                                }
                            }
                        }

                        if (needRotMatrix) cs.restoreGraphicsState()
                    }
                }
                doc.save(out)
            }
            return out
        } catch (t: Throwable) {
            try { out.delete() } catch (_: Exception) {}
            throw t
        }
    }

    fun saveOutput() {
        if (readyFile == null) return
        if (patches.isEmpty() && pageBgs.isEmpty()) {
            EprintNotifier.notifyInfo(EprintLang.t("No changes to save", "कोई बदलाव नहीं है"))
            return
        }
        isBusy = true; busyLabel = "Saving vector sharp PDF..."
        scope.launch(Dispatchers.IO) {
            var out: File? = null
            try {
                out = buildEditedPdfToCache()
                val outName = PdfToolHelper.buildCleanOutputName(fileName, "Edited", "pdf")
                val uri = PdfToolHelper.savePdfFileToDownloads(ctx, out, outName)
                withContext(Dispatchers.Main) {
                    isBusy = false; EprintHaptics.confirm(view); EprintNotifier.notifyPdfSaved(savedUri = uri)
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError("Low memory — try fewer pages") }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError("Save failed") }
            } finally {
                try { out?.delete() } catch (_: Exception) {}
            }
        }
    }

    fun shareOutput() {
        if (readyFile == null) return
        if (patches.isEmpty() && pageBgs.isEmpty()) {
            EprintNotifier.notifyInfo(EprintLang.t("No changes to share", "शेयर करने के लिए कोई बदलाव नहीं"))
            return
        }
        isBusy = true; busyLabel = "Preparing PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val out = buildEditedPdfToCache()
                withContext(Dispatchers.Main) {
                    isBusy = false; EprintHaptics.confirm(view)
                    EprintShareHelper.shareCacheFile(ctx, out, "application/pdf", "Share Edited PDF")
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError("Low memory — try fewer pages") }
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
        // ==================== TOP BAR ====================
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(
                onClick = onBack,
                shape = RoundedCornerShape(10.dp),
                color = Color(0xFF142631),
                border = BorderStroke(1.dp, Color(0xFF254454))
            ) {
                Box(Modifier.padding(7.dp)) {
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
                        modifier = Modifier.size(32.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Add, "Add", tint = Color.White, modifier = Modifier.size(19.dp))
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
                            leadingIcon = { Icon(Icons.Default.FormatColorFill, null, tint = Color(0xFF38BDF8), modifier = Modifier.size(18.dp)) },
                            onClick = { showPlusMenu = false; addNewBox("", openEditor = false, useBg = true) }
                        )
                        DropdownMenuItem(
                            text = { Text("Today's Date", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) },
                            leadingIcon = { Icon(Icons.Default.CalendarToday, null, tint = Color(0xFFFBBF24), modifier = Modifier.size(18.dp)) },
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
                Text(EprintLang.t("Edit PDF", "PDF एडिट करें"), color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (readyFile != null) {
                        val modeTag = when (barMode) {
                            EditorBarMode.PAGE -> "Page selected"
                            EditorBarMode.TEXT -> "Text selected"
                            EditorBarMode.NORMAL -> "${pagePatches.size} edit(s)"
                        }
                        "Pg ${pageIdx + 1}/$pageCount • $modeTag"
                    } else EprintLang.t("Offline • Gov IDs blocked", "ऑफ़लाइन • सरकारी ID ब्लॉक"),
                    color = Color(0xFF2DD4BF), fontSize = 9.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }

            val rf = readyFile
            if (rf != null) {
                if (pageCount > 1) {
                    IconButton(onClick = { if (!isBusy && pageIdx > 0) loadPage(rf, pageIdx - 1) }, modifier = Modifier.size(26.dp)) {
                        Icon(Icons.Default.ChevronLeft, null, tint = Color.White)
                    }
                    IconButton(onClick = { if (!isBusy && pageIdx < pageCount - 1) loadPage(rf, pageIdx + 1) }, modifier = Modifier.size(26.dp)) {
                        Icon(Icons.Default.ChevronRight, null, tint = Color.White)
                    }
                }
                if (zoom > 1.05f) {
                    Surface(
                        onClick = { zoom = 1f; pan = Offset.Zero; EprintHaptics.tick(view) },
                        shape = RoundedCornerShape(7.dp),
                        color = Color(0xFF152A35),
                        border = BorderStroke(1.dp, Color(0xFF2DD4BF))
                    ) { Text("Fit", color = Color(0xFF2DD4BF), fontSize = 9.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)) }
                }
                IconButton(
                    enabled = undoStack.isNotEmpty(),
                    onClick = {
                        redoStack.add(snapshotState())
                        val prev = undoStack.removeAt(undoStack.lastIndex)
                        patches.clear(); patches.addAll(prev.patches)
                        pageBgs.clear(); pageBgs.putAll(prev.pageBgs)
                        selectedId = null; selectedLine = null; subPanel = ActiveSubPanel.NONE
                        EprintHaptics.tick(view)
                    },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(Icons.Default.Undo, "Undo", tint = if (undoStack.isNotEmpty()) Color(0xFF2DD4BF) else Color(0xFF475569), modifier = Modifier.size(18.dp))
                }
                IconButton(
                    enabled = redoStack.isNotEmpty(),
                    onClick = {
                        undoStack.add(snapshotState())
                        val next = redoStack.removeAt(redoStack.lastIndex)
                        patches.clear(); patches.addAll(next.patches)
                        pageBgs.clear(); pageBgs.putAll(next.pageBgs)
                        selectedId = null; selectedLine = null; subPanel = ActiveSubPanel.NONE
                        EprintHaptics.tick(view)
                    },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(Icons.Default.Redo, "Redo", tint = if (redoStack.isNotEmpty()) Color(0xFF2DD4BF) else Color(0xFF475569), modifier = Modifier.size(18.dp))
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
            val bmp = displayPageBmp
            if (readyFile == null || bmp == null) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Box(
                        modifier = Modifier.size(76.dp).background(Brush.linearGradient(listOf(Color(0xFFEF4444), Color(0xFFF97316))), CircleShape),
                        contentAlignment = Alignment.Center
                    ) { Icon(Icons.Default.EditNote, null, tint = Color.White, modifier = Modifier.size(38.dp)) }
                    Text(
                        EprintLang.t("Edit PDF Offline (HOT)", "PDF ऑफ़लाइन एडिट करें (HOT)"),
                        color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.ExtraBold, textAlign = TextAlign.Center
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
                            Text(
                                EprintLang.t(
                                    "✅ Allowed use: Fix small typos in resumes, applications, invoices, notes & forms (30 offline PDF fonts + page color gradients).",
                                    "✅ सही उपयोग: रिज़्यूमे, आवेदन पत्र, इनवॉइस, नोट्स व फ़ॉर्म की छोटी गलतियाँ सुधारें (30 ऑफ़लाइन PDF फ़ॉन्ट + पेज कलर ग्रेडिएंट)।"
                                ),
                                color = Color(0xFFCBD5E1), fontSize = 11.sp, lineHeight = 15.sp
                            )
                            Text(
                                EprintLang.t(
                                    "🚫 Strictly prohibited: Aadhaar, PAN, Voter ID, Driving Licence, Passport or any government ID cannot be edited here. AI Guard blocks them automatically.",
                                    "🚫 सख़्त मनाही: Aadhaar, PAN, Voter ID, Driving Licence, Passport या कोई भी सरकारी पहचान पत्र इसमें एडिट नहीं हो सकता। AI गार्ड इसे अपने-आप ब्लॉक कर देगा।"
                                ),
                                color = Color(0xFFFCA5A5), fontSize = 11.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold
                            )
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
                        Text(EprintLang.t("Select PDF", "PDF चुनें"), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    }
                }
            } else {
                val pImg = remember(bmp) { bmp.asImageBitmap() }
                val rotBtnDx = with(density) { 26.dp.toPx() }
                val rotBtnDy = with(density) { 36.dp.toPx() }
                val btnDrawR = with(density) { 14.dp.toPx() }
                val btnHitR = with(density) { 24.dp.toPx() }
                val cornerHitR = with(density) { 26.dp.toPx() }
                val edgeHitR = with(density) { 22.dp.toPx() }
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(bmp, pageIdx) {
                            awaitEachGesture {
                                val down = awaitFirstDown(requireUnconsumed = false)
                                val vw = size.width.toFloat(); val vh = size.height.toFloat()
                                canvasWidthPx = vw; canvasHeightPx = vh
                                val baseFit = min(vw / bmp.width.toFloat(), vh / bmp.height.toFloat()) * 0.93f
                                val dw = bmp.width * baseFit * zoom
                                val dh = bmp.height * baseFit * zoom
                                val imgL = (vw - dw) * 0.5f + pan.x
                                val imgT = (vh - dh) * 0.5f + pan.y

                                val eyeTarget = eyedropperTarget
                                if (eyeTarget != null) {
                                    val px = (((down.position.x - imgL) / dw) * bmp.width).roundToInt().coerceIn(0, bmp.width - 1)
                                    val py = (((down.position.y - imgT) / dh) * bmp.height).roundToInt().coerceIn(0, bmp.height - 1)
                                    val picked = bmp.getPixel(px, py)
                                    when (eyeTarget) {
                                        ColorTarget.TEXT -> { pushUndo(); updateSelected { it.copy(textColor = picked) } }
                                        ColorTarget.BG -> { pushUndo(); updateSelected { it.copy(bgColor = picked, useBgPatch = true) } }
                                        ColorTarget.PAGE -> setPageBgWithSync(if (picked == AndroidColor.WHITE) PageBgStyle.None else PageBgStyle.Solid(picked))
                                    }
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
                                    val rotBtnPos = rotatePoint(mx - rotBtnDx, cb + rotBtnDy, mx, my, rad)
                                    val moveBtnPos = rotatePoint(mx + rotBtnDx, cb + rotBtnDy, mx, my, rad)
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
                                        (rotBtnPos - down.position).getDistance() < btnHitR -> { hitPatchId = curSel.id; hitHandle = PatchDragHandle.ROTATE }
                                        (moveBtnPos - down.position).getDistance() < btnHitR -> { hitPatchId = curSel.id; hitHandle = PatchDragHandle.MOVE }
                                        nc != null && (nc.second - down.position).getDistance() < cornerHitR -> { hitPatchId = curSel.id; hitHandle = nc.first }
                                        ne != null && (ne.second - down.position).getDistance() < edgeHitR -> { hitPatchId = curSel.id; hitHandle = ne.first }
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
                                        pageSelected = false
                                        subPanel = ActiveSubPanel.NONE
                                        hitPatchId = other.id
                                        hitHandle = PatchDragHandle.MOVE
                                        EprintHaptics.tick(view)
                                    }
                                }

                                var didPinch = false; var didDrag = false; var pushed = false
                                var lastPos = down.position
                                do {
                                    val ev = awaitPointerEvent()
                                    if (ev.changes.count { it.pressed } >= 2) {
                                        didPinch = true
                                        resizingBadge = null
                                        val nz = (zoom * ev.calculateZoom()).coerceIn(1f, 5f)
                                        val dp = ev.calculatePan()
                                        zoom = nz
                                        val maxPx = ((nz - 1f) * vw * 0.55f).coerceAtLeast(0f)
                                        val maxPy = ((nz - 1f) * vh * 0.55f).coerceAtLeast(0f)
                                        pan = if (nz <= 1.02f) Offset.Zero else Offset((pan.x + dp.x).coerceIn(-maxPx, maxPx), (pan.y + dp.y).coerceIn(-maxPy, maxPy))
                                        ev.changes.forEach { it.consume() }
                                    } else if (!didPinch && hitPatchId != null && hitHandle != PatchDragHandle.NONE) {
                                        val ch = ev.changes.firstOrNull { it.pressed } ?: break
                                        lastPos = ch.position
                                        if ((ch.position - down.position).getDistance() > 5f) didDrag = true
                                        val dx = (ch.position.x - ch.previousPosition.x) / dw.coerceAtLeast(1f)
                                        val dy = (ch.position.y - ch.previousPosition.y) / dh.coerceAtLeast(1f)
                                        if (!pushed && (dx != 0f || dy != 0f)) { pushUndo(); pushed = true }
                                        val idx = patches.indexOfFirst { it.id == hitPatchId }
                                        if (idx >= 0) {
                                            val p = patches[idx]
                                            val minW = 0.04f; val minH = 0.014f
                                            val np = when (hitHandle) {
                                                PatchDragHandle.ROTATE -> {
                                                    val mx = sx((p.left + p.right) * 0.5f); val my = sy((p.top + p.bottom) * 0.5f)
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
                                            patches[idx] = np
                                            // Live Canva-style w/h badge while resizing!
                                            if (hitHandle != PatchDragHandle.MOVE && hitHandle != PatchDragHandle.ROTATE) {
                                                val wCm = (np.right - np.left) * 21.0f
                                                val hCm = (np.bottom - np.top) * 29.7f
                                                resizingBadge = Offset(sx((np.left + np.right) * 0.5f), sy(np.top) - 28.dp.toPx()) to
                                                    String.format(Locale.US, "w: %.1f  h: %.1f", wCm, hCm)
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
                                                pan = Offset((pan.x + (ch.position.x - ch.previousPosition.x)).coerceIn(-maxPx, maxPx), (pan.y + (ch.position.y - ch.previousPosition.y)).coerceIn(-maxPy, maxPy))
                                                ch.consume()
                                            }
                                        }
                                    }
                                } while (ev.changes.any { it.pressed })
                                resizingBadge = null

                                // Clean Canva-style TAP routing (NO auto-keyboard popup!)
                                if (!didPinch && !didDrag && hitPatchId == null) {
                                    val nx = (lastPos.x - imgL) / dw.coerceAtLeast(1f)
                                    val ny = (lastPos.y - imgT) / dh.coerceAtLeast(1f)
                                    val insidePage = nx in 0f..1f && ny in 0f..1f
                                    if (!insidePage) {
                                        // Tap outside page margin -> NORMAL mode (deselect everything!)
                                        selectedId = null; selectedLine = null; pageSelected = false; subPanel = ActiveSubPanel.NONE
                                    } else {
                                        val lines = detectedLinesMap[pageIdx].orEmpty()
                                        val hitLine = lines.firstOrNull { ln ->
                                            nx in (ln.left - 0.008f)..(ln.right + 0.008f) &&
                                                ny in (ln.top - 0.005f)..(ln.bottom + 0.005f)
                                        }
                                        if (hitLine != null) {
                                            val existing = patches.firstOrNull { p ->
                                                p.pageIndex == pageIdx && (
                                                    (p.origLineTop != null && p.origLineLeft != null &&
                                                        abs(p.origLineTop - hitLine.top) < 0.008f &&
                                                        abs(p.origLineLeft - hitLine.left) < 0.012f) ||
                                                        (abs(p.top - hitLine.top) < 0.015f &&
                                                            abs(p.left - hitLine.left) < 0.03f)
                                                    )
                                            }
                                            if (existing != null) {
                                                selectedId = existing.id; selectedLine = null
                                            } else {
                                                selectedId = null; selectedLine = hitLine
                                            }
                                            pageSelected = false
                                            subPanel = ActiveSubPanel.NONE
                                            EprintHaptics.tick(view)
                                        } else {
                                            // Tap blank space INSIDE page:
                                            // 1) If text/line was selected -> simply deselect it (clean Canva feel!)
                                            // 2) If page was already selected -> toggle page off!
                                            // 3) Otherwise -> select whole page for color/gradient!
                                            if (selectedId != null || selectedLine != null) {
                                                selectedId = null
                                                selectedLine = null
                                                pageSelected = false
                                                subPanel = ActiveSubPanel.NONE
                                            } else if (pageSelected) {
                                                pageSelected = false
                                                subPanel = ActiveSubPanel.NONE
                                            } else {
                                                pageSelected = true
                                                subPanel = ActiveSubPanel.PAGE_COLOR
                                            }
                                            EprintHaptics.tick(view)
                                        }
                                    }
                                }
                            }
                        }
                ) {
                    canvasWidthPx = size.width; canvasHeightPx = size.height
                    val baseFit = min(size.width / bmp.width.toFloat(), size.height / bmp.height.toFloat()) * 0.93f
                    val dw = bmp.width * baseFit * zoom
                    val dh = bmp.height * baseFit * zoom
                    val imgL = (size.width - dw) * 0.5f + pan.x
                    val imgT = (size.height - dh) * 0.5f + pan.y

                    drawImage(
                        image = pImg,
                        dstOffset = IntOffset(imgL.roundToInt(), imgT.roundToInt()),
                        dstSize = IntSize(dw.roundToInt().coerceAtLeast(1), dh.roundToInt().coerceAtLeast(1))
                    )

                    // Whole-page Canva purple border in PAGE mode!
                    if (pageSelected) {
                        drawRect(
                            color = Color(0xFF8B5CF6),
                            topLeft = Offset(imgL - 3f, imgT - 3f),
                            size = Size(dw + 6f, dh + 6f),
                            style = Stroke(width = 5f)
                        )
                    }

                    // Draw cached patches & text overlays
                    patches.filter { it.pageIndex == pageIdx }.forEach { p ->
                        val cl = imgL + p.left * dw; val ct = imgT + p.top * dh
                        val cr = imgL + p.right * dw; val cb = imgT + p.bottom * dh
                        val rw = (cr - cl).coerceAtLeast(8f); val rh = (cb - ct).coerceAtLeast(8f)
                        val mx = (cl + cr) * 0.5f; val my = (ct + cb) * 0.5f
                        val rwi = rw.roundToInt().coerceAtLeast(8); val rhi = rh.roundToInt().coerceAtLeast(8)

                        val maxOvW = if (zoom > 2f) 2048 else 1600
                        val maxOvH = if (zoom > 2f) 1536 else 1200
                        val scaleDown = min(1f, min(maxOvW / rwi.toFloat(), maxOvH / rhi.toFloat()))
                        val ovW = (rwi * scaleDown).roundToInt().coerceAtLeast(24)
                        val ovH = (rhi * scaleDown).roundToInt().coerceAtLeast(16)
                        val ovPageH = dh * scaleDown
                        val cacheKey = "${p.id}|${p.text}|${p.bgColor}|${p.useBgPatch}|${p.textColor}|${p.fontSizeSp.roundToInt()}|${p.fontFamily.name}|${p.isBold}|${p.isItalic}|${p.isUnderline}|${p.isStrike}|${(p.strokeWeight * 10).roundToInt()}|${p.align.name}|${(p.letterSpacingEm * 100).roundToInt()}|${(p.lineSpacingMult * 100).roundToInt()}|$ovW|$ovH|${ovPageH.roundToInt()}"
                        val ov = overlayCache.getOrPut(cacheKey) {
                            renderPatchOverlayBitmap(ctx, p, ovW, ovH, ovPageH)
                        }

                        val isSel = p.id == selectedId
                        val bgForContrast = if (p.useBgPatch) p.bgColor else sampleRegionMedianColor(bmp, p.left, p.top, p.right, p.bottom)
                        val (borderColor, handleColor) = computeContrastColors(bgForContrast)

                        withTransform({
                            if (p.rotationDeg != 0f) rotate(p.rotationDeg, Offset(mx, my))
                        }) {
                            drawImage(image = ov.asImageBitmap(), dstOffset = IntOffset(cl.roundToInt(), ct.roundToInt()), dstSize = IntSize(rwi, rhi))
                            if (isSel) {
                                val cornerR = with(density) { 5.dp.toPx() }
                                val edgeLen = with(density) { 14.dp.toPx() }
                                val edgeThick = with(density) { 5.dp.toPx() }
                                val edgeHalfL = edgeLen * 0.5f
                                val edgeHalfT = edgeThick * 0.5f
                                val borderW = with(density) { 1.4.dp.toPx() }
                                val strokeW = with(density) { 1.2.dp.toPx() }
                                drawRect(color = borderColor, topLeft = Offset(cl, ct), size = Size(rw, rh), style = Stroke(width = borderW))
                                // Canva-style white circular corner handles + side pills (density scaled)
                                val corners = listOf(Offset(cl, ct), Offset(cr, ct), Offset(cr, cb), Offset(cl, cb))
                                corners.forEach { pt ->
                                    drawCircle(Color.White, radius = cornerR, center = pt)
                                    drawCircle(handleColor, radius = cornerR, center = pt, style = Stroke(strokeW))
                                }
                                drawRoundRect(Color.White, Offset(cl - edgeHalfT, my - edgeHalfL), Size(edgeThick, edgeLen), CornerRadius(edgeHalfT))
                                drawRoundRect(handleColor, Offset(cl - edgeHalfT, my - edgeHalfL), Size(edgeThick, edgeLen), CornerRadius(edgeHalfT), style = Stroke(strokeW))
                                drawRoundRect(Color.White, Offset(cr - edgeHalfT, my - edgeHalfL), Size(edgeThick, edgeLen), CornerRadius(edgeHalfT))
                                drawRoundRect(handleColor, Offset(cr - edgeHalfT, my - edgeHalfL), Size(edgeThick, edgeLen), CornerRadius(edgeHalfT), style = Stroke(strokeW))
                                drawRoundRect(Color.White, Offset(mx - edgeHalfL, ct - edgeHalfT), Size(edgeLen, edgeThick), CornerRadius(edgeHalfT))
                                drawRoundRect(handleColor, Offset(mx - edgeHalfL, ct - edgeHalfT), Size(edgeLen, edgeThick), CornerRadius(edgeHalfT), style = Stroke(strokeW))
                                drawRoundRect(Color.White, Offset(mx - edgeHalfL, cb - edgeHalfT), Size(edgeLen, edgeThick), CornerRadius(edgeHalfT))
                                drawRoundRect(handleColor, Offset(mx - edgeHalfL, cb - edgeHalfT), Size(edgeLen, edgeThick), CornerRadius(edgeHalfT), style = Stroke(strokeW))

                                // Canva-style Rotate (↻) and Move (✛) white circles matching dp hit targets
                                val rc = Offset(mx - rotBtnDx, cb + rotBtnDy)
                                val mc = Offset(mx + rotBtnDx, cb + rotBtnDy)
                                val icoR = btnDrawR * 0.45f
                                drawCircle(Color.White, radius = btnDrawR, center = rc)
                                drawCircle(borderColor, radius = btnDrawR, center = rc, style = Stroke(2.2f))
                                drawArc(handleColor, -40f, 270f, false, Offset(rc.x - icoR, rc.y - icoR), Size(icoR * 2f, icoR * 2f), style = Stroke(2.4f, cap = StrokeCap.Round))
                                // Rotate arrowhead
                                drawLine(handleColor, Offset(rc.x + icoR * 0.75f, rc.y - icoR * 0.62f), Offset(rc.x + icoR * 1.25f, rc.y - icoR * 1.25f), 2.2f, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(rc.x + icoR * 0.75f, rc.y - icoR * 0.62f), Offset(rc.x + icoR * 0.12f, rc.y - icoR * 0.75f), 2.2f, cap = StrokeCap.Round)
                                drawCircle(Color.White, radius = btnDrawR, center = mc)
                                drawCircle(borderColor, radius = btnDrawR, center = mc, style = Stroke(2.2f))
                                drawLine(handleColor, Offset(mc.x - icoR, mc.y), Offset(mc.x + icoR, mc.y), 2.2f, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(mc.x, mc.y - icoR), Offset(mc.x, mc.y + icoR), 2.2f, cap = StrokeCap.Round)
                                // Move 4-way arrowheads
                                val ah = icoR * 0.38f
                                drawLine(handleColor, Offset(mc.x, mc.y - icoR), Offset(mc.x - ah, mc.y - icoR + ah), 2f, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(mc.x, mc.y - icoR), Offset(mc.x + ah, mc.y - icoR + ah), 2f, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(mc.x, mc.y + icoR), Offset(mc.x - ah, mc.y + icoR - ah), 2f, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(mc.x, mc.y + icoR), Offset(mc.x + ah, mc.y + icoR - ah), 2f, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(mc.x - icoR, mc.y), Offset(mc.x - icoR + ah, mc.y - ah), 2f, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(mc.x - icoR, mc.y), Offset(mc.x - icoR + ah, mc.y + ah), 2f, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(mc.x + icoR, mc.y), Offset(mc.x + icoR - ah, mc.y - ah), 2f, cap = StrokeCap.Round)
                                drawLine(handleColor, Offset(mc.x + icoR, mc.y), Offset(mc.x + icoR - ah, mc.y + ah), 2f, cap = StrokeCap.Round)
                            }
                        }
                    }

                    // Dashed border around tapped existing PDF line (2-step Canva selection!)
                    val ln = selectedLine
                    if (ln != null && ln.pageIndex == pageIdx) {
                        val cl = imgL + ln.left * dw; val ct = imgT + ln.top * dh
                        val rw = ((ln.right - ln.left) * dw).coerceAtLeast(10f)
                        val rh = ((ln.bottom - ln.top) * dh).coerceAtLeast(10f)
                        drawRect(color = Color(0x228B5CF6), topLeft = Offset(cl, ct), size = Size(rw, rh))
                        drawRect(
                            color = Color(0xFF7C3AED),
                            topLeft = Offset(cl, ct),
                            size = Size(rw, rh),
                            style = Stroke(width = 3.2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 6f), 0f))
                        )
                    }
                }

                // Slimmer Canva-style Floating Mini Action Bar strictly ABOVE selected box/line (NEVER covers text!)
                val floatBounds: Pair<Float, Float>? = run {
                    val baseFit = min(canvasWidthPx / bmp.width.toFloat(), canvasHeightPx / bmp.height.toFloat()) * 0.93f
                    val dw = bmp.width * baseFit * zoom; val dh = bmp.height * baseFit * zoom
                    val imgT = (canvasHeightPx - dh) * 0.5f + pan.y
                    val curLine = selectedLine
                    when {
                        selectedPatch != null -> (imgT + selectedPatch.top * dh) to (imgT + selectedPatch.bottom * dh)
                        curLine != null -> (imgT + curLine.top * dh) to (imgT + curLine.bottom * dh)
                        else -> null
                    }
                }
                if (floatBounds != null && resizingBadge == null && eyedropperTarget == null) {
                    val (boxTopPx, boxBottomPx) = floatBounds
                    val pillH = with(density) { 36.dp.toPx() }
                    val gapAbove = with(density) { 10.dp.toPx() }
                    val gapBelow = with(density) { 16.dp.toPx() }
                    val minTop = with(density) { 8.dp.toPx() }
                    val maxTop = (canvasHeightPx - pillH - with(density) { 8.dp.toPx() }).coerceAtLeast(minTop)
                    val aboveTop = boxTopPx - pillH - gapAbove
                    val belowTop = boxBottomPx + (if (selectedPatch != null) rotBtnDy + btnDrawR else 0f) + gapBelow
                    val targetYPx = if (aboveTop >= minTop) aboveTop else belowTop.coerceIn(minTop, maxTop)
                    val yDp = with(density) { targetYPx.toDp() }
                    Box(modifier = Modifier.fillMaxSize()) {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = Color(0xF5FFFFFF),
                            shadowElevation = 5.dp,
                            border = BorderStroke(1.dp, Color(0xFFE2E8F0)),
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = yDp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(0.dp)
                            ) {
                                MiniFloatIcon(Icons.Default.Edit, Color(0xFF7C3AED), "Edit") { openEditForSelection() }
                                if (selectedPatch != null) {
                                    MiniFloatIcon(
                                        if (selectedPatch.useBgPatch) Icons.Default.Layers else Icons.Default.LayersClear,
                                        Color(0xFF0D9488),
                                        "Patch"
                                    ) {
                                        pushUndo(); updateSelected { it.copy(useBgPatch = !it.useBgPatch) }; EprintHaptics.tick(view)
                                    }
                                    MiniFloatIcon(Icons.Default.ContentCopy, Color(0xFF0284C7), "Copy") {
                                        pushUndo()
                                        val pw = selectedPatch.right - selectedPatch.left; val ph = selectedPatch.bottom - selectedPatch.top
                                        val nl = (selectedPatch.left + 0.03f).coerceIn(0f, 1f - pw)
                                        val nt = (selectedPatch.top + 0.03f).coerceIn(0f, 1f - ph)
                                        val cp = selectedPatch.copy(id = nextPatchId++, left = nl, top = nt, right = nl + pw, bottom = nt + ph, isLineReplace = false, origLineTop = null, origLineLeft = null)
                                        patches.add(cp); selectedId = cp.id; EprintHaptics.tick(view)
                                    }
                                    MiniFloatIcon(Icons.Default.DeleteOutline, Color(0xFFDC2626), "Delete") {
                                        pushUndo(); patches.removeAll { it.id == selectedPatch.id }; selectedId = null; subPanel = ActiveSubPanel.NONE; EprintHaptics.tick(view)
                                    }
                                }
                            }
                        }
                    }
                }

                // Live `w: h:` Resize Badge!
                val rb = resizingBadge
                if (rb != null) {
                    val yDp = with(density) { rb.first.y.coerceIn(10f, (canvasHeightPx - 40f).coerceAtLeast(10f)).toDp() }
                    Box(modifier = Modifier.fillMaxSize()) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xE60F172A),
                            border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = yDp)
                        ) {
                            Text(rb.second, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                        }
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
                    Row(modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Default.Colorize, null, tint = Color.White, modifier = Modifier.size(16.dp))
                        Text("Tap any area on PDF to pick color", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        Icon(Icons.Default.Close, "Cancel", tint = Color(0xFF99F6E4), modifier = Modifier.size(16.dp).clickable { eyedropperTarget = null })
                    }
                }
            }

            if (isBusy) PdfBusyPill(busyLabel)
        }

        // ==================== CANVA-STYLE EXPANDABLE SUB-PANEL ====================
        if (readyFile != null && subPanel != ActiveSubPanel.NONE) {
            Surface(
                color = Color(0xFF102029),
                border = BorderStroke(0.6.dp, Color(0xFF284656)),
                modifier = Modifier.fillMaxWidth()
            ) {
                when (subPanel) {
                    ActiveSubPanel.PAGE_COLOR -> {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("Page Colour (Text stays crystal clear)", color = Color(0xFF94A3B8), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                if (currentPageBg !is PageBgStyle.None) {
                                    Text(
                                        "Reset",
                                        color = Color(0xFFF87171),
                                        fontSize = 10.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(end = 10.dp).clickable { setPageBgWithSync(PageBgStyle.None); EprintHaptics.tick(view) }
                                    )
                                }
                                Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable { subPanel = ActiveSubPanel.NONE })
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                // Rainbow `+` Color Wheel Button (Canva exact style!)
                                RainbowPlusCircle { showColorWheelFor = ColorTarget.PAGE }
                                // 16 Solid presets
                                pageSolidPresets.forEach { argb ->
                                    val isSel = currentPageBg is PageBgStyle.Solid && currentPageBg.argb == argb
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .background(Color(argb))
                                            .border(if (isSel) 2.5.dp else 1.dp, if (isSel) Color(0xFF8B5CF6) else Color(0xFF64748B), CircleShape)
                                            .clickable {
                                                setPageBgWithSync(if (argb == AndroidColor.WHITE) PageBgStyle.None else PageBgStyle.Solid(argb))
                                                EprintHaptics.tick(view)
                                            }
                                    )
                                }
                                // Divider dot
                                Box(Modifier.width(1.dp).height(22.dp).background(Color(0xFF335769)))
                                // 14 Gradient presets
                                pageGradientPresets.forEach { g ->
                                    val isSel = currentPageBg == g
                                    Box(
                                        modifier = Modifier
                                            .size(32.dp)
                                            .clip(CircleShape)
                                            .background(Brush.linearGradient(listOf(Color(g.startArgb), Color(g.endArgb))))
                                            .border(if (isSel) 2.5.dp else 1.dp, if (isSel) Color(0xFF8B5CF6) else Color.White.copy(alpha = 0.5f), CircleShape)
                                            .clickable { setPageBgWithSync(g); EprintHaptics.tick(view) }
                                    )
                                }
                            }
                        }
                    }

                    ActiveSubPanel.TEXT_COLOR -> if (selectedPatch != null) {
                        QuickColorStrip(
                            title = "Text",
                            swatches = listOf(AndroidColor.BLACK, AndroidColor.WHITE, AndroidColor.rgb(29, 78, 216), AndroidColor.rgb(185, 28, 28), AndroidColor.rgb(15, 118, 110), AndroidColor.rgb(124, 58, 237), AndroidColor.rgb(217, 119, 6)),
                            selectedColor = selectedPatch.textColor,
                            onPick = { c ->
                                if (selectedPatch.textColor != c) {
                                    updateSelected { it.copy(textColor = c) }
                                }
                                EprintHaptics.tick(view)
                            },
                            onOpenWheel = {
                                if (stripStartState == null) stripStartState = snapshotState()
                                colorRevertSnapshot = selectedPatch.textColor
                                showColorWheelFor = ColorTarget.TEXT
                            },
                            onDone = {
                                val before = stripStartState
                                if (before != null && before != snapshotState()) {
                                    if (undoStack.size >= 30) undoStack.removeAt(0)
                                    undoStack.add(before)
                                    redoStack.clear()
                                }
                                stripStartState = null
                                colorRevertSnapshot = null
                                subPanel = ActiveSubPanel.NONE
                            },
                            onCancel = {
                                val before = stripStartState
                                if (before != null) {
                                    patches.clear(); patches.addAll(before.patches)
                                    pageBgs.clear(); pageBgs.putAll(before.pageBgs)
                                } else {
                                    colorRevertSnapshot?.let { old -> updateSelected { it.copy(textColor = old) } }
                                }
                                stripStartState = null
                                colorRevertSnapshot = null
                                subPanel = ActiveSubPanel.NONE
                            }
                        )
                    }

                    ActiveSubPanel.BG_COLOR -> if (selectedPatch != null) {
                        QuickColorStrip(
                            title = "BG",
                            swatches = listOf(AndroidColor.WHITE, AndroidColor.rgb(254, 249, 195), AndroidColor.rgb(241, 245, 249), AndroidColor.rgb(219, 234, 254), AndroidColor.rgb(15, 23, 42)),
                            selectedColor = if (selectedPatch.useBgPatch) selectedPatch.bgColor else null,
                            showBgToggles = true,
                            useBgPatch = selectedPatch.useBgPatch,
                            onToggleNoPatch = { updateSelected { it.copy(useBgPatch = !it.useBgPatch) }; EprintHaptics.tick(view) },
                            onAutoBg = {
                                val srcBmp = displayPageBmp ?: return@QuickColorStrip
                                val c = sampleSurroundingBgColor(srcBmp, selectedPatch.left, selectedPatch.top, selectedPatch.right, selectedPatch.bottom)
                                updateSelected { it.copy(bgColor = c, useBgPatch = true) }
                                EprintNotifier.notifyInfo("BG matched")
                            },
                            onPick = { c ->
                                if (selectedPatch.bgColor != c || !selectedPatch.useBgPatch) {
                                    updateSelected { it.copy(bgColor = c, useBgPatch = true) }
                                }
                                EprintHaptics.tick(view)
                            },
                            onOpenWheel = {
                                if (stripStartState == null) stripStartState = snapshotState()
                                colorRevertSnapshot = selectedPatch.bgColor
                                bgUsePatchRevertSnapshot = selectedPatch.useBgPatch
                                showColorWheelFor = ColorTarget.BG
                            },
                            onDone = {
                                val before = stripStartState
                                if (before != null && before != snapshotState()) {
                                    if (undoStack.size >= 30) undoStack.removeAt(0)
                                    undoStack.add(before)
                                    redoStack.clear()
                                }
                                stripStartState = null
                                colorRevertSnapshot = null
                                bgUsePatchRevertSnapshot = null
                                subPanel = ActiveSubPanel.NONE
                            },
                            onCancel = {
                                val before = stripStartState
                                if (before != null) {
                                    patches.clear(); patches.addAll(before.patches)
                                    pageBgs.clear(); pageBgs.putAll(before.pageBgs)
                                } else {
                                    val oldCol = colorRevertSnapshot
                                    val oldUse = bgUsePatchRevertSnapshot
                                    if (oldCol != null || oldUse != null) {
                                        updateSelected { p ->
                                            p.copy(
                                                bgColor = oldCol ?: p.bgColor,
                                                useBgPatch = oldUse ?: p.useBgPatch
                                            )
                                        }
                                    }
                                }
                                stripStartState = null
                                colorRevertSnapshot = null
                                bgUsePatchRevertSnapshot = null
                                subPanel = ActiveSubPanel.NONE
                            }
                        )
                    }

                    ActiveSubPanel.SIZE -> if (selectedPatch != null) {
                        fun applySize(newSize: Float, recordUndo: Boolean) {
                            val clamped = newSize.coerceIn(5f, 60f)
                            if (recordUndo) pushUndo()
                            updateSelected { p ->
                                // Expand height automatically when text grows, without squashing a manually resized tall box
                                val neededH = measureNeededHeightNorm(ctx, p, clamped)
                                val curH = p.bottom - p.top
                                val newH = maxOf(curH, neededH)
                                var nt = p.top
                                var nb = nt + newH
                                if (nb > 1f) { nb = 1f; nt = (1f - newH).coerceAtLeast(0f) }
                                p.copy(fontSizeSp = clamped, top = nt, bottom = nb)
                            }
                        }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Size", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            SmallStepCircle("-") { applySize(selectedPatch.fontSizeSp - 1f, recordUndo = true); EprintHaptics.tick(view) }
                            CanvaSlimSlider(
                                value = selectedPatch.fontSizeSp,
                                valueRange = 5f..60f,
                                activeColor = Color(0xFF2DD4BF),
                                onDragStart = { pushUndo() },
                                onValueChange = { nv -> applySize(nv, recordUndo = false) },
                                modifier = Modifier.weight(1f)
                            )
                            SmallStepCircle("+") { applySize(selectedPatch.fontSizeSp + 1f, recordUndo = true); EprintHaptics.tick(view) }
                            Text("${selectedPatch.fontSizeSp.roundToInt()}", color = Color(0xFF2DD4BF), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(24.dp), textAlign = TextAlign.End)
                            Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable { subPanel = ActiveSubPanel.NONE })
                        }
                    }

                    ActiveSubPanel.WEIGHT -> if (selectedPatch != null) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Thick", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            SmallStepCircle("-") { pushUndo(); updateSelected { it.copy(strokeWeight = (it.strokeWeight - 0.5f).coerceIn(0f, 10f)) }; EprintHaptics.tick(view) }
                            CanvaSlimSlider(
                                value = selectedPatch.strokeWeight,
                                valueRange = 0f..10f,
                                activeColor = Color(0xFF22D3EE),
                                onDragStart = { pushUndo() },
                                onValueChange = { nv -> updateSelected { it.copy(strokeWeight = nv) } },
                                modifier = Modifier.weight(1f)
                            )
                            SmallStepCircle("+") { pushUndo(); updateSelected { it.copy(strokeWeight = (it.strokeWeight + 0.5f).coerceIn(0f, 10f)) }; EprintHaptics.tick(view) }
                            Text(String.format(Locale.US, "%.1f", selectedPatch.strokeWeight), color = Color(0xFF22D3EE), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(28.dp), textAlign = TextAlign.End)
                            Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable { subPanel = ActiveSubPanel.NONE })
                        }
                    }

                    ActiveSubPanel.FORMAT -> if (selectedPatch != null) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                FormatPill("B", selectedPatch.isBold, bold = true, modifier = Modifier.weight(1f)) { pushUndo(); updateSelected { it.copy(isBold = !it.isBold) }; EprintHaptics.tick(view) }
                                FormatPill("I", selectedPatch.isItalic, modifier = Modifier.weight(1f)) { pushUndo(); updateSelected { it.copy(isItalic = !it.isItalic) }; EprintHaptics.tick(view) }
                                FormatPill("U", selectedPatch.isUnderline, modifier = Modifier.weight(1f)) { pushUndo(); updateSelected { it.copy(isUnderline = !it.isUnderline) }; EprintHaptics.tick(view) }
                                FormatPill("S", selectedPatch.isStrike, modifier = Modifier.weight(1f)) { pushUndo(); updateSelected { it.copy(isStrike = !it.isStrike) }; EprintHaptics.tick(view) }
                                FormatPill("aA", false, modifier = Modifier.weight(1f)) {
                                    pushUndo()
                                    val next = when {
                                        selectedPatch.text == selectedPatch.text.uppercase(Locale.getDefault()) -> selectedPatch.text.lowercase(Locale.getDefault())
                                        else -> selectedPatch.text.uppercase(Locale.getDefault())
                                    }
                                    updateSelected { it.copy(text = next) }
                                    EprintHaptics.tick(view)
                                }
                                Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable { subPanel = ActiveSubPanel.NONE })
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf(
                                    Triple(EditTextAlign.LEFT, "Left", Icons.Default.FormatAlignLeft),
                                    Triple(EditTextAlign.CENTER, "Center", Icons.Default.FormatAlignCenter),
                                    Triple(EditTextAlign.RIGHT, "Right", Icons.Default.FormatAlignRight)
                                ).forEach { (al, lb, ic) ->
                                    val sel = selectedPatch.align == al
                                    Surface(
                                        onClick = { if (selectedPatch.align != al) { pushUndo(); updateSelected { it.copy(align = al) } }; EprintHaptics.tick(view) },
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (sel) Color(0xFF7C3AED) else Color(0xFF1A313D),
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                                            Icon(ic, null, tint = Color.White, modifier = Modifier.size(15.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text(lb, color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    ActiveSubPanel.SPACING -> if (selectedPatch != null) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Letter", color = Color(0xFF94A3B8), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(44.dp))
                                CanvaSlimSlider(
                                    value = selectedPatch.letterSpacingEm,
                                    valueRange = -0.05f..0.35f,
                                    activeColor = Color(0xFFF97316),
                                    onDragStart = { pushUndo() },
                                    onValueChange = { nv -> updateSelected { it.copy(letterSpacingEm = nv) } },
                                    modifier = Modifier.weight(1f)
                                )
                                Text("${(selectedPatch.letterSpacingEm * 100).roundToInt()}", color = Color(0xFFFDBA74), fontSize = 10.sp, modifier = Modifier.width(24.dp), textAlign = TextAlign.End)
                                Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable { subPanel = ActiveSubPanel.NONE })
                            }
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Line", color = Color(0xFF94A3B8), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(44.dp))
                                CanvaSlimSlider(
                                    value = selectedPatch.lineSpacingMult,
                                    valueRange = 0.85f..2.2f,
                                    activeColor = Color(0xFF2DD4BF),
                                    onDragStart = { pushUndo() },
                                    onValueChange = { nv -> updateSelected { it.copy(lineSpacingMult = nv) } },
                                    modifier = Modifier.weight(1f)
                                )
                                Text(String.format(Locale.US, "%.1f", selectedPatch.lineSpacingMult), color = Color(0xFF2DD4BF), fontSize = 10.sp, modifier = Modifier.width(24.dp), textAlign = TextAlign.End)
                                Spacer(Modifier.width(20.dp))
                            }
                        }
                    }

                    ActiveSubPanel.NUDGE -> if (selectedPatch != null) {
                        val step = 0.004f
                        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text("Nudge", color = Color(0xFF94A3B8), fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                            NudgeBtn(Icons.Default.ArrowBack, Modifier.weight(1f)) { pushUndo(); updateSelected { val w = it.right - it.left; val nl = (it.left - step).coerceIn(0f, 1f - w); it.copy(left = nl, right = nl + w) }; EprintHaptics.tick(view) }
                            NudgeBtn(Icons.Default.ArrowUpward, Modifier.weight(1f)) { pushUndo(); updateSelected { val h = it.bottom - it.top; val nt = (it.top - step).coerceIn(0f, 1f - h); it.copy(top = nt, bottom = nt + h) }; EprintHaptics.tick(view) }
                            NudgeBtn(Icons.Default.ArrowDownward, Modifier.weight(1f)) { pushUndo(); updateSelected { val h = it.bottom - it.top; val nt = (it.top + step).coerceIn(0f, 1f - h); it.copy(top = nt, bottom = nt + h) }; EprintHaptics.tick(view) }
                            NudgeBtn(Icons.Default.ArrowForward, Modifier.weight(1f)) { pushUndo(); updateSelected { val w = it.right - it.left; val nl = (it.left + step).coerceIn(0f, 1f - w); it.copy(left = nl, right = nl + w) }; EprintHaptics.tick(view) }
                            Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable { subPanel = ActiveSubPanel.NONE })
                        }
                    }

                    ActiveSubPanel.FONT -> if (selectedPatch != null) {
                        FontPickerSheetInline(
                            ctx = ctx,
                            selected = selectedPatch.fontFamily,
                            onSelect = { ff -> pushUndo(); updateSelected { it.copy(fontFamily = ff) }; EprintHaptics.tick(view) },
                            onDone = { subPanel = ActiveSubPanel.NONE }
                        )
                    }

                    ActiveSubPanel.LAYERS -> {
                        Column(Modifier.fillMaxWidth().heightIn(max = 180.dp).padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text("Layers (${pagePatches.size})", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
                                Icon(Icons.Default.Close, "Close", tint = Color(0xFF94A3B8), modifier = Modifier.size(20.dp).clickable { subPanel = ActiveSubPanel.NONE })
                            }
                            if (pagePatches.isEmpty()) {
                                Text("No edits on this page yet. Tap any text or + to add.", color = Color(0xFF94A3B8), fontSize = 11.sp, modifier = Modifier.padding(vertical = 8.dp))
                            } else {
                                LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    itemsIndexed(pagePatches.reversed()) { _, item ->
                                        val isCur = item.id == selectedId
                                        Surface(
                                            onClick = { selectedId = item.id; selectedLine = null; pageSelected = false; EprintHaptics.tick(view) },
                                            shape = RoundedCornerShape(8.dp),
                                            color = if (isCur) Color(0xFF1E3A4A) else Color(0xFF152630),
                                            border = BorderStroke(1.dp, if (isCur) Color(0xFF8B5CF6) else Color(0xFF284656))
                                        ) {
                                            Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Icon(if (item.text.isNotEmpty()) Icons.Default.TextFields else Icons.Default.FormatColorFill, null, tint = Color(0xFF2DD4BF), modifier = Modifier.size(16.dp))
                                                Text(item.text.ifBlank { "BG Patch" }, color = Color.White, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                                Icon(Icons.Default.DeleteOutline, "Delete", tint = Color(0xFFF87171), modifier = Modifier.size(17.dp).clickable {
                                                    pushUndo(); patches.removeAll { it.id == item.id }; if (selectedId == item.id) selectedId = null; EprintHaptics.tick(view)
                                                })
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    else -> {}
                }
            }
        }

        // ==================== 3-MODE CONTEXTUAL COLORFUL ICON TOOLBAR ====================
        if (readyFile != null) {
            Column(modifier = Modifier.fillMaxWidth().background(Color(0xFF0C1820))) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    when (barMode) {
                        EditorBarMode.NORMAL -> {
                            CanvaToolIcon(Icons.Default.TextFields, "Add Text", Color(0xFF0D9488), false) { addNewBox("", openEditor = true, useBg = false) }
                            CanvaToolIcon(Icons.Default.FormatColorFill, "BG Patch", Color(0xFF0284C7), false) { addNewBox("", openEditor = false, useBg = true) }
                            CanvaToolIcon(Icons.Default.Palette, "Page Color", Color(0xFF7C3AED), subPanel == ActiveSubPanel.PAGE_COLOR) { pageSelected = true; subPanel = ActiveSubPanel.PAGE_COLOR }
                            CanvaToolIcon(Icons.Default.CalendarToday, "Date", Color(0xFFD97706), false) {
                                val today = SimpleDateFormat("dd/MM/yyyy", Locale.US).format(Date())
                                addNewBox(today, openEditor = false, useBg = false)
                                EprintNotifier.notifyInfo("Date added: $today")
                            }
                            CanvaToolIcon(Icons.Default.Layers, "Layers", Color(0xFFDB2777), subPanel == ActiveSubPanel.LAYERS) {
                                subPanel = if (subPanel == ActiveSubPanel.LAYERS) ActiveSubPanel.NONE else ActiveSubPanel.LAYERS
                            }
                        }

                        EditorBarMode.PAGE -> {
                            CanvaToolIcon(Icons.Default.Palette, "Colour", Color(0xFF7C3AED), subPanel == ActiveSubPanel.PAGE_COLOR, rainbow = true) {
                                subPanel = if (subPanel == ActiveSubPanel.PAGE_COLOR) ActiveSubPanel.NONE else ActiveSubPanel.PAGE_COLOR
                            }
                            CanvaToolIcon(Icons.Default.FormatColorReset, "Reset BG", Color(0xFF64748B), false) {
                                setPageBgWithSync(PageBgStyle.None); EprintHaptics.tick(view); EprintNotifier.notifyInfo("Page reset to original")
                            }
                            CanvaToolIcon(Icons.Default.TextFields, "Add Text", Color(0xFF0D9488), false) { addNewBox("", openEditor = true, useBg = false) }
                            CanvaToolIcon(Icons.Default.FormatColorFill, "BG Patch", Color(0xFF0284C7), false) { addNewBox("", openEditor = false, useBg = true) }
                            CanvaToolIcon(Icons.Default.Layers, "Layers", Color(0xFFDB2777), subPanel == ActiveSubPanel.LAYERS) {
                                subPanel = if (subPanel == ActiveSubPanel.LAYERS) ActiveSubPanel.NONE else ActiveSubPanel.LAYERS
                            }
                        }

                        EditorBarMode.TEXT -> {
                            val hasLine = selectedLine != null
                            CanvaToolIcon(
                                icon = if (hasLine) Icons.Default.Edit else Icons.Default.Keyboard,
                                label = if (hasLine) "Edit Line" else "Edit",
                                accent = if (hasLine) Color(0xFFF59E0B) else Color(0xFF0D9488),
                                active = showTextEditor || hasLine
                            ) { openEditForSelection() }

                            if (selectedPatch != null) {
                                CanvaToolIcon(Icons.Default.FontDownload, "Font", Color(0xFF6366F1), subPanel == ActiveSubPanel.FONT) {
                                    subPanel = if (subPanel == ActiveSubPanel.FONT) ActiveSubPanel.NONE else ActiveSubPanel.FONT
                                }
                                CanvaToolIcon(Icons.Default.FormatSize, "Size", Color(0xFF0284C7), subPanel == ActiveSubPanel.SIZE) {
                                    subPanel = if (subPanel == ActiveSubPanel.SIZE) ActiveSubPanel.NONE else ActiveSubPanel.SIZE
                                }
                                CanvaToolIcon(Icons.Default.LineWeight, "Thick", Color(0xFF06B6D4), subPanel == ActiveSubPanel.WEIGHT) {
                                    subPanel = if (subPanel == ActiveSubPanel.WEIGHT) ActiveSubPanel.NONE else ActiveSubPanel.WEIGHT
                                }
                                CanvaToolIcon(Icons.Default.Palette, "Colour", Color(0xFFEC4899), subPanel == ActiveSubPanel.TEXT_COLOR, rainbow = true) {
                                    if (subPanel == ActiveSubPanel.TEXT_COLOR) {
                                        stripStartState = null; colorRevertSnapshot = null; subPanel = ActiveSubPanel.NONE
                                    } else {
                                        stripStartState = snapshotState()
                                        colorRevertSnapshot = selectedPatch.textColor
                                        subPanel = ActiveSubPanel.TEXT_COLOR
                                    }
                                }
                                CanvaToolIcon(Icons.Default.TextFormat, "Format", Color(0xFF8B5CF6), subPanel == ActiveSubPanel.FORMAT) {
                                    subPanel = if (subPanel == ActiveSubPanel.FORMAT) ActiveSubPanel.NONE else ActiveSubPanel.FORMAT
                                }
                                CanvaToolIcon(Icons.Default.FormatLineSpacing, "Spacing", Color(0xFFF97316), subPanel == ActiveSubPanel.SPACING) {
                                    subPanel = if (subPanel == ActiveSubPanel.SPACING) ActiveSubPanel.NONE else ActiveSubPanel.SPACING
                                }
                                CanvaToolIcon(
                                    if (selectedPatch.useBgPatch) Icons.Default.Layers else Icons.Default.LayersClear,
                                    if (selectedPatch.useBgPatch) "Patch ON" else "No BG",
                                    Color(0xFF14B8A6),
                                    selectedPatch.useBgPatch
                                ) { pushUndo(); updateSelected { it.copy(useBgPatch = !it.useBgPatch) }; EprintHaptics.tick(view) }
                                CanvaToolIcon(Icons.Default.FormatColorFill, "BG Color", Color(0xFF0EA5E9), subPanel == ActiveSubPanel.BG_COLOR) {
                                    if (subPanel == ActiveSubPanel.BG_COLOR) {
                                        stripStartState = null; colorRevertSnapshot = null; bgUsePatchRevertSnapshot = null; subPanel = ActiveSubPanel.NONE
                                    } else {
                                        stripStartState = snapshotState()
                                        colorRevertSnapshot = selectedPatch.bgColor
                                        bgUsePatchRevertSnapshot = selectedPatch.useBgPatch
                                        subPanel = ActiveSubPanel.BG_COLOR
                                    }
                                }
                                CanvaToolIcon(Icons.Default.OpenWith, "Nudge", Color(0xFF10B981), subPanel == ActiveSubPanel.NUDGE) {
                                    subPanel = if (subPanel == ActiveSubPanel.NUDGE) ActiveSubPanel.NONE else ActiveSubPanel.NUDGE
                                }
                                CanvaToolIcon(Icons.Default.Layers, "Layers", Color(0xFFDB2777), subPanel == ActiveSubPanel.LAYERS) {
                                    subPanel = if (subPanel == ActiveSubPanel.LAYERS) ActiveSubPanel.NONE else ActiveSubPanel.LAYERS
                                }
                                CanvaToolIcon(Icons.Default.ContentCopy, "Copy", Color(0xFF475569), false) {
                                    pushUndo()
                                    val pw = selectedPatch.right - selectedPatch.left; val ph = selectedPatch.bottom - selectedPatch.top
                                    val nl = (selectedPatch.left + 0.03f).coerceIn(0f, 1f - pw)
                                    val nt = (selectedPatch.top + 0.03f).coerceIn(0f, 1f - ph)
                                    val cp = selectedPatch.copy(id = nextPatchId++, left = nl, top = nt, right = nl + pw, bottom = nt + ph, isLineReplace = false, origLineTop = null, origLineLeft = null)
                                    patches.add(cp); selectedId = cp.id; EprintHaptics.tick(view)
                                }
                                CanvaToolIcon(Icons.Default.DeleteOutline, "Delete", Color(0xFFDC2626), false) {
                                    pushUndo(); patches.removeAll { it.id == selectedPatch.id }; selectedId = null; subPanel = ActiveSubPanel.NONE; EprintHaptics.tick(view)
                                }
                            }
                        }
                    }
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
        val key = lineBeingEdited?.let { "line_${it.pageIndex}_${it.left}_${it.top}" } ?: "patch_${selectedPatch?.id}"
        var txt by remember(key) { mutableStateOf(initialTxt) }
        var caseMode by remember(key) { mutableIntStateOf(0) }
        Dialog(
            onDismissRequest = { showTextEditor = false; editingLineForDialog = null },
            properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    shape = RoundedCornerShape(18.dp),
                    color = Color(0xFF0E1D26),
                    border = BorderStroke(1.5.dp, if (lineBeingEdited != null) Color(0xFFF59E0B) else Color(0xFF2DD4BF)),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 190.dp, max = 380.dp)
                ) {
                    Column(Modifier.fillMaxWidth()) {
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
                            if (lineBeingEdited != null) Text("Edit Line", color = Color(0xFFFDE047), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { showTextEditor = false; editingLineForDialog = null }) { Text("CANCEL", color = Color(0xFFCBD5E1), fontWeight = FontWeight.Bold, fontSize = 12.sp) }
                            Button(
                                onClick = {
                                    pushUndo()
                                    val bmp = displayPageBmp
                                    val raw = rawPageBmp ?: bmp
                                    if (lineBeingEdited != null && bmp != null && raw != null) {
                                        val bgMatch = sampleSurroundingBgColor(bmp, lineBeingEdited.left, lineBeingEdited.top, lineBeingEdited.right, lineBeingEdited.bottom)
                                        val autoBold = detectLineBoldness(raw, lineBeingEdited.left, lineBeingEdited.top, lineBeingEdited.right, lineBeingEdited.bottom)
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
                                            fontFamily = if (autoBold) EditFontFamily.POPPINS_BOLD else EditFontFamily.POPPINS_REG,
                                            isBold = autoBold,
                                            strokeWeight = if (autoBold) 0.6f else 0f,
                                            isLineReplace = true,
                                            origLineTop = lineBeingEdited.top,
                                            origLineLeft = lineBeingEdited.left
                                        )
                                        patches.add(newP); selectedId = newP.id; selectedLine = null
                                    } else {
                                        updateSelected { it.copy(text = txt) }
                                    }
                                    editingLineForDialog = null; showTextEditor = false; EprintHaptics.confirm(view)
                                },
                                shape = RoundedCornerShape(8.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
                            ) { Text("OK", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp) }
                        }

                        OutlinedTextField(
                            value = txt,
                            onValueChange = { txt = it },
                            placeholder = { Text("Type text (English / हिंदी / Math + − × ÷ ₹ %)", color = Color(0xFF64748B), fontSize = 14.sp) },
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedTextColor = Color.White,
                                unfocusedTextColor = Color.White,
                                focusedBorderColor = Color.Transparent,
                                unfocusedBorderColor = Color.Transparent,
                                cursorColor = Color(0xFF2DD4BF)
                            ),
                            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(min = 120.dp, max = 300.dp).padding(horizontal = 6.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }

    // ==================== FULL HSV COLOR WHEEL DIALOG ====================
    val wheelTarget = showColorWheelFor
    if (wheelTarget != null) {
        val initial = when (wheelTarget) {
            ColorTarget.TEXT -> selectedPatch?.textColor ?: AndroidColor.BLACK
            ColorTarget.BG -> selectedPatch?.bgColor ?: AndroidColor.WHITE
            ColorTarget.PAGE -> (currentPageBg as? PageBgStyle.Solid)?.argb ?: AndroidColor.WHITE
        }
        ColorWheelPickerDialog(
            initialColor = initial,
            onDismiss = { showColorWheelFor = null },
            onEyedropper = {
                stripStartState = null
                colorRevertSnapshot = null
                bgUsePatchRevertSnapshot = null
                showColorWheelFor = null
                subPanel = ActiveSubPanel.NONE
                eyedropperTarget = wheelTarget
                EprintNotifier.notifyInfo("Tap PDF to pick color")
            },
            onConfirm = { picked ->
                when (wheelTarget) {
                    ColorTarget.TEXT -> {
                        val before = stripStartState ?: snapshotState()
                        updateSelected { it.copy(textColor = picked) }
                        if (before != snapshotState()) {
                            if (undoStack.size >= 30) undoStack.removeAt(0)
                            undoStack.add(before)
                            redoStack.clear()
                        }
                        stripStartState = null
                        subPanel = ActiveSubPanel.NONE
                    }
                    ColorTarget.BG -> {
                        val before = stripStartState ?: snapshotState()
                        updateSelected { it.copy(bgColor = picked, useBgPatch = true) }
                        if (before != snapshotState()) {
                            if (undoStack.size >= 30) undoStack.removeAt(0)
                            undoStack.add(before)
                            redoStack.clear()
                        }
                        stripStartState = null
                        subPanel = ActiveSubPanel.NONE
                    }
                    ColorTarget.PAGE -> setPageBgWithSync(if (picked == AndroidColor.WHITE) PageBgStyle.None else PageBgStyle.Solid(picked))
                }
                colorRevertSnapshot = null; bgUsePatchRevertSnapshot = null; showColorWheelFor = null; EprintHaptics.confirm(view)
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
                    Text(
                        EprintLang.t(
                            "For safety and legal compliance, government ID documents (Aadhaar, PAN, Voter ID, Driving Licence, Passport) cannot be edited here. This file has been deleted from the app.",
                            "सुरक्षा और कानून के कारण सरकारी पहचान पत्र (Aadhaar, PAN, Voter ID, Driving Licence, Passport) इस टूल में एडिट नहीं किए जा सकते। यह फ़ाइल ऐप से हटा दी गई है।"
                        ),
                        color = Color(0xFFCBD5E1), fontSize = 11.5.sp, lineHeight = 16.sp, textAlign = TextAlign.Center
                    )
                    Button(onClick = { blockedGovIdReason = null }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444), contentColor = Color.White), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) {
                        Text("OK, Understand", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }

    if (showUnlockDialog && lockedTempFile != null) {
        PdfUnlockGlassDialog(
            fileName = fileName,
            passwordError = unlockError,
            isBusy = isBusy,
            onDismiss = {
                try { lockedTempFile?.delete() } catch (_: Exception) {}
                showUnlockDialog = false; unlockError = null; lockedTempFile = null
            },
            onUnlock = { pw -> lockedTempFile?.let { ingest(it, fileName, pw) } }
        )
    }
}

// ==================== CANVA-STYLE UI COMPONENTS ====================

@Composable
private fun CanvaToolIcon(
    icon: ImageVector,
    label: String,
    accent: Color,
    active: Boolean,
    rainbow: Boolean = false,
    onClick: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp), modifier = Modifier.clickable(onClick = onClick)) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .then(
                    if (rainbow && !active) {
                        Modifier
                            .background(Color.White)
                            .border(2.5.dp, Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)), CircleShape)
                    } else {
                        Modifier
                            .background(if (active) accent else Color.White)
                            .border(if (active) 2.dp else 1.dp, if (active) Color.White else accent.copy(alpha = 0.55f), CircleShape)
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(imageVector = icon, contentDescription = label, tint = if (active) Color.White else accent, modifier = Modifier.size(19.dp))
        }
        Text(label, color = if (active) Color(0xFF2DD4BF) else Color(0xFFE2E8F0), fontSize = 9.5.sp, fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun RainbowPlusCircle(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(Color.White)
            .border(3.dp, Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)), CircleShape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(Icons.Default.Add, "Custom color", tint = Color(0xFF0F172A), modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun MiniFloatIcon(icon: ImageVector, tint: Color, desc: String, onClick: () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(32.dp)) {
        Icon(icon, desc, tint = tint, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun FormatPill(label: String, active: Boolean, bold: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(8.dp),
        color = if (active) Color(0xFF7C3AED) else Color(0xFF1A313D),
        border = BorderStroke(1.dp, if (active) Color(0xFFC4B5FD) else Color(0xFF2B4C5E)),
        modifier = modifier
    ) {
        Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
            Text(label, color = Color.White, fontSize = 12.sp, fontWeight = if (bold || active) FontWeight.ExtraBold else FontWeight.SemiBold)
        }
    }
}

@Composable
private fun NudgeBtn(icon: ImageVector, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(8.dp), color = Color(0xFF1A313D), border = BorderStroke(1.dp, Color(0xFF2DD4BF)), modifier = modifier) {
        Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
    }
}

@Composable
private fun SmallStepCircle(symbol: String, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = CircleShape, color = Color(0xFF1A313D), border = BorderStroke(1.dp, Color(0xFF2DD4BF)), modifier = Modifier.size(26.dp)) {
        Box(contentAlignment = Alignment.Center) { Text(symbol, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp) }
    }
}

@Composable
private fun CanvaSlimSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    activeColor: Color,
    onValueChange: (Float) -> Unit,
    onDragStart: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val frac = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val latestOnChange by rememberUpdatedState(onValueChange)
    val latestOnStart by rememberUpdatedState(onDragStart)
    val latestValue by rememberUpdatedState(value)
    Canvas(
        modifier = modifier
            .height(26.dp)
            .pointerInput(valueRange.start, valueRange.endInclusive) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val pad = 8.dp.toPx()
                    var started = false
                    fun emit(x: Float) {
                        val usable = (size.width - pad * 2f).coerceAtLeast(1f)
                        val f = ((x - pad) / usable).coerceIn(0f, 1f)
                        val next = valueRange.start + f * span
                        if (!started && abs(next - latestValue) > 0.0001f) {
                            started = true
                            latestOnStart()
                        }
                        if (started) latestOnChange(next)
                    }
                    emit(down.position.x)
                    do {
                        val ev = awaitPointerEvent()
                        val ch = ev.changes.firstOrNull { it.pressed } ?: break
                        emit(ch.position.x)
                        ch.consume()
                    } while (ev.changes.any { it.pressed })
                }
            }
    ) {
        val pad = 8.dp.toPx()
        val cy = size.height * 0.5f
        val trackW = (size.width - pad * 2f).coerceAtLeast(1f)
        val thumbX = pad + frac * trackW
        val trackH = 4.dp.toPx()
        drawLine(Color(0xFF284656), Offset(pad, cy), Offset(size.width - pad, cy), trackH, cap = StrokeCap.Round)
        drawLine(activeColor, Offset(pad, cy), Offset(thumbX, cy), trackH, cap = StrokeCap.Round)
        drawCircle(Color.White, radius = 7.5.dp.toPx(), center = Offset(thumbX, cy))
        drawCircle(activeColor, radius = 7.5.dp.toPx(), center = Offset(thumbX, cy), style = Stroke(2.dp.toPx()))
    }
}

@Composable
private fun FontPickerSheetInline(
    ctx: Context,
    selected: EditFontFamily,
    onSelect: (EditFontFamily) -> Unit,
    onDone: () -> Unit
) {
    var cat by remember { mutableStateOf(FontCategory.ALL) }
    val filtered = remember(cat) {
        if (cat == FontCategory.ALL) EditFontFamily.entries else EditFontFamily.entries.filter { cat in it.categories }
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FontCategory.entries.forEach { c ->
                    val sel = cat == c
                    Surface(
                        onClick = { cat = c },
                        shape = RoundedCornerShape(14.dp),
                        color = if (sel) Color(0xFF7C3AED) else Color(0xFF1A313D),
                        border = BorderStroke(1.dp, if (sel) Color(0xFFC4B5FD) else Color(0xFF2B4C5E))
                    ) {
                        Text(c.label, color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                    }
                }
            }
            Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable(onClick = onDone))
        }
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            filtered.forEach { ff ->
                val isSel = selected == ff
                val composeFf = remember(ff) { PdfBundledFonts.getComposeFamily(ctx, ff) }
                Surface(
                    onClick = { onSelect(ff) },
                    shape = RoundedCornerShape(10.dp),
                    color = if (isSel) Color(0xFF0D9488) else Color(0xFF152630),
                    border = BorderStroke(if (isSel) 1.6.dp else 1.dp, if (isSel) Color(0xFF2DD4BF) else Color(0xFF2B4C5E))
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(ff.sample, color = Color.White, fontSize = 13.5.sp, fontFamily = composeFf, maxLines = 1)
                        Text(ff.label, color = if (isSel) Color(0xFFCCFBF1) else Color(0xFF94A3B8), fontSize = 9.sp, maxLines = 1)
                    }
                }
            }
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
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(title, color = Color(0xFF94A3B8), fontSize = 10.sp, fontWeight = FontWeight.Bold)
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
            RainbowPlusCircle(onOpenWheel)
            swatches.forEach { col ->
                val isSel = selectedColor == col
                Surface(onClick = { onPick(col) }, shape = CircleShape, color = Color(col), border = BorderStroke(if (isSel) 2.2.dp else 1.dp, if (isSel) Color(0xFF2DD4BF) else Color(0xFF64748B)), modifier = Modifier.size(28.dp)) {}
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

    LaunchedEffect(hue, sat, value) { hexInput = toHexString(AndroidColor.HSVToColor(floatArrayOf(hue, sat, value))) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(shape = RoundedCornerShape(20.dp), color = Color(0xFF102029), border = BorderStroke(1.5.dp, Color(0xFF2DD4BF)), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.size(44.dp).clip(CircleShape).background(Color(currentArgb)).border(2.dp, Color.White, CircleShape))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
                    CanvaSlimSlider(value = sat, valueRange = 0f..1f, activeColor = Color(AndroidColor.HSVToColor(floatArrayOf(hue, 1f, 1f))), onValueChange = { sat = it }, modifier = Modifier.fillMaxWidth())
                }
                Column(Modifier.fillMaxWidth()) {
                    Text("Brightness", color = Color(0xFF94A3B8), fontSize = 10.sp)
                    CanvaSlimSlider(value = value, valueRange = 0f..1f, activeColor = Color(0xFF2DD4BF), onValueChange = { value = it }, modifier = Modifier.fillMaxWidth())
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) { Text("CANCEL", color = Color(0xFFCBD5E1), fontWeight = FontWeight.Bold) }
                    Button(onClick = { onConfirm(currentArgb) }, colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White), modifier = Modifier.weight(1f)) { Text("OK", fontWeight = FontWeight.ExtraBold) }
                }
            }
            }
        }
    }
}
