package com.docusnap.studio.ui

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.graphics.Typeface
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTransformGestures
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.docusnap.studio.core.PdfPasswordRequiredException
import com.docusnap.studio.core.PdfWrongPasswordException
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix as PdfMatrix
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

private enum class PageNumPos(val label: String) {
    BOTTOM_CENTER("Bottom C"),
    BOTTOM_RIGHT("Bottom R"),
    TOP_RIGHT("Top R")
}

private enum class PageNumFmt(val label: String) {
    SIMPLE("1"),
    OF_TOTAL("1 / N"),
    PAGE_PREFIX("Page 1")
}

private enum class WmToolPanel {
    NONE, TEXT, POSITION, ROTATE, COLOR, OPACITY, SIZE, PAGE_NO, PAGES
}

private fun wmReadPageSizePt(pdfFile: File, pageIndex: Int): Pair<Float, Float> {
    return try {
        PDDocument.load(pdfFile).use { doc ->
            if (pageIndex !in 0 until doc.numberOfPages) return@use 595.28f to 841.89f
            val page = doc.getPage(pageIndex)
            val mb = page.cropBox ?: page.mediaBox
            val rot = ((page.rotation % 360) + 360) % 360
            val w = if (rot % 180 != 0) mb.height else mb.width
            val h = if (rot % 180 != 0) mb.width else mb.height
            w.coerceAtLeast(100f) to h.coerceAtLeast(100f)
        }
    } catch (_: Exception) {
        595.28f to 841.89f
    }
}

private val wmPresetColors = listOf(
    AndroidColor.rgb(100, 116, 139), // Slate Grey
    AndroidColor.rgb(220, 38, 38),   // Red
    AndroidColor.rgb(37, 99, 235),   // Blue
    AndroidColor.rgb(15, 118, 110),  // Teal
    AndroidColor.rgb(15, 23, 42),    // Dark Slate / Black
    AndroidColor.rgb(217, 119, 6),   // Amber / Orange
    AndroidColor.rgb(124, 58, 237),  // Violet
    AndroidColor.rgb(22, 163, 74)    // Green
)

private val wmTextPresets = listOf("CONFIDENTIAL", "DUPLICATE", "COPY", "DRAFT", "ORIGINAL")

private fun wmToHex(argb: Int): String = String.format(Locale.US, "#%06X", argb and 0xFFFFFF)

private fun wmParseHex(input: String): Int? {
    val clean = input.trim().removePrefix("#")
    if (clean.length != 6) return null
    return try { (0xFF shl 24) or (clean.toLong(16).toInt() and 0xFFFFFF) } catch (_: Exception) { null }
}

private fun wmRotationMatrix(rotation: Int, pw: Float, ph: Float, lx: Float, ly: Float): PdfMatrix {
    val r = ((rotation % 360) + 360) % 360
    return when (r) {
        90 -> PdfMatrix(0f, 1f, -1f, 0f, lx + pw, ly)
        180 -> PdfMatrix(-1f, 0f, 0f, -1f, lx + pw, ly + ph)
        270 -> PdfMatrix(0f, -1f, 1f, 0f, lx, ly + ph)
        else -> PdfMatrix(1f, 0f, 0f, 1f, lx, ly)
    }
}

@Composable
fun PdfWatermarkScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    var readyFile by remember { mutableStateOf<File?>(null) }
    var fileName by remember { mutableStateOf("") }
    var pageCount by remember { mutableIntStateOf(0) }
    var pageIdx by remember { mutableIntStateOf(0) }
    var previewBmp by remember { mutableStateOf<Bitmap?>(null) }

    // Watermark options (live real-time preview!)
    var watermarkOn by remember { mutableStateOf(true) }
    var watermarkText by remember { mutableStateOf("CONFIDENTIAL") }
    var wmOpacity by remember { mutableFloatStateOf(0.24f) }
    var wmFontSize by remember { mutableFloatStateOf(46f) }
    var wmAngleDeg by remember { mutableFloatStateOf(45f) } // -45° .. 0° .. +45°
    var wmPosX by remember { mutableFloatStateOf(0.5f) } // 0.10 .. 0.90 (horizontal center)
    var wmPosY by remember { mutableFloatStateOf(0.5f) } // 0.08 .. 0.92 (top -> bottom)
    var wmColorArgb by remember { mutableIntStateOf(wmPresetColors[0]) }
    var pageWidthPt by remember { mutableFloatStateOf(595.28f) }

    // Arimo Bold is metric-identical to Helvetica Bold — guarantees 1:1 preview vs PDF match!
    val wmPreviewFontFamily = remember(ctx) {
        try {
            FontFamily(Typeface.createFromAsset(ctx.assets, "fonts/arimo_bold.ttf"))
        } catch (_: Exception) {
            FontFamily.SansSerif
        }
    }

    // Page Number options
    var pageNumOn by remember { mutableStateOf(true) }
    var pageNumPos by remember { mutableStateOf(PageNumPos.BOTTOM_CENTER) }
    var pageNumFmt by remember { mutableStateOf(PageNumFmt.OF_TOTAL) }

    // Canva-style scrollable toolbar active popup strip
    var activePanel by remember { mutableStateOf(WmToolPanel.NONE) }
    var showColorWheel by remember { mutableStateOf(false) }

    var lockedTempFile by remember { mutableStateOf<File?>(null) }
    var showUnlockDialog by remember { mutableStateOf(false) }
    var unlockError by remember { mutableStateOf<String?>(null) }

    var isBusy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }
    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    fun loadPreviewPage(file: File, idx: Int) {
        if (idx !in 0 until pageCount) return
        isBusy = true
        busyLabel = "Loading page ${idx + 1}..."
        scope.launch(Dispatchers.IO) {
            val (pwPt, _) = wmReadPageSizePt(file, idx)
            val pv = PdfToolHelper.renderPage(file, idx, maxSide = 1400, forPrint = true)
            withContext(Dispatchers.Main) {
                if (pv != null) {
                    pageIdx = idx
                    pageWidthPt = pwPt
                    previewBmp = pv
                    zoom = 1f; pan = Offset.Zero
                } else {
                    EprintNotifier.notifyError("Cannot load page ${idx + 1}")
                }
                isBusy = false
            }
        }
    }

    fun ingest(file: File, name: String, password: String?) {
        isBusy = true
        busyLabel = if (password.isNullOrEmpty()) "Opening PDF..." else "Unlocking PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val (unlocked, count) = PdfToolHelper.openOrUnlock(ctx, file, password)
                val (pwPt, _) = wmReadPageSizePt(unlocked, 0)
                val pv = PdfToolHelper.renderPage(unlocked, 0, maxSide = 1400, forPrint = true)
                withContext(Dispatchers.Main) {
                    val prevReady = readyFile
                    val prevLocked = lockedTempFile
                    if (prevReady != null && prevReady != unlocked) {
                        try { prevReady.delete() } catch (_: Exception) {}
                    }
                    if (prevLocked != null && prevLocked != unlocked) {
                        try { prevLocked.delete() } catch (_: Exception) {}
                    }
                    readyFile = unlocked
                    fileName = name
                    pageCount = count
                    pageIdx = 0
                    pageWidthPt = pwPt
                    previewBmp = pv
                    activePanel = WmToolPanel.NONE
                    zoom = 1f; pan = Offset.Zero
                    showUnlockDialog = false; unlockError = null; lockedTempFile = null
                    isBusy = false
                    EprintHaptics.confirm(view)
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
                    val tmp = PdfToolHelper.copyToCache(ctx, uri, "wm")
                    withContext(Dispatchers.Main) { ingest(tmp, name, null) }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError("Cannot read PDF") }
                }
            }
        }
    }

    /** Strip non-ASCII chars safely for Helvetica Type1 PDF vector font. */
    fun sanitizeAscii(s: String): String = s.filter { it.code in 32..126 }.trim()
    val hasNonAscii = remember(watermarkText) { watermarkText.any { it.code !in 32..126 } }

    fun buildStampedPdfToCache(): File {
        val src = readyFile ?: error("No PDF")
        PDFBoxResourceLoader.init(ctx.applicationContext)
        val out = File(ctx.cacheDir, "Watermarked_PDF_${System.nanoTime()}.pdf")
        val cleanWm = sanitizeAscii(watermarkText)
        val wr = (wmColorArgb shr 16) and 0xFF
        val wg = (wmColorArgb shr 8) and 0xFF
        val wb = wmColorArgb and 0xFF
        try {
            PDDocument.load(src).use { doc ->
                val total = doc.numberOfPages
                val wmFont = PDType1Font.HELVETICA_BOLD
                val numFont = PDType1Font.HELVETICA
                for (i in 0 until total) {
                    val page = doc.getPage(i)
                    val mb = page.cropBox ?: page.mediaBox
                    val rawW = mb.width
                    val rawH = mb.height
                    val rawLx = mb.lowerLeftX
                    val rawLy = mb.lowerLeftY
                    val origRot = ((page.rotation % 360) + 360) % 360
                    val visW = if (origRot % 180 != 0) rawH else rawW
                    val visH = if (origRot % 180 != 0) rawW else rawH
                    val baseLx = if (origRot != 0) 0f else rawLx
                    val baseLy = if (origRot != 0) 0f else rawLy

                    PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                        if (origRot != 0) {
                            cs.saveGraphicsState()
                            cs.transform(wmRotationMatrix(origRot, rawW, rawH, rawLx, rawLy))
                        }
                        if (watermarkOn && cleanWm.isNotEmpty()) {
                            cs.saveGraphicsState()
                            val gs = PDExtendedGraphicsState().apply {
                                nonStrokingAlphaConstant = wmOpacity.coerceIn(0.05f, 0.90f)
                            }
                            cs.setGraphicsStateParameters(gs)
                            cs.setNonStrokingColor(wr, wg, wb)
                            val tw = (wmFont.getStringWidth(cleanWm) / 1000f) * wmFontSize
                            cs.beginText()
                            cs.setFont(wmFont, wmFontSize)
                            val m = PdfMatrix()
                            m.translate(baseLx + visW * wmPosX, baseLy + visH * (1f - wmPosY))
                            if (abs(wmAngleDeg) > 0.05f) m.rotate(Math.toRadians(wmAngleDeg.toDouble()))
                            m.translate(-tw * 0.5f, -wmFontSize * 0.35f)
                            cs.setTextMatrix(m)
                            cs.showText(cleanWm)
                            cs.endText()
                            cs.restoreGraphicsState()
                        }
                        if (pageNumOn) {
                            val label = when (pageNumFmt) {
                                PageNumFmt.SIMPLE -> "${i + 1}"
                                PageNumFmt.OF_TOTAL -> "${i + 1} / $total"
                                PageNumFmt.PAGE_PREFIX -> "Page ${i + 1}"
                            }
                            val fSize = 11f
                            val lw = (numFont.getStringWidth(label) / 1000f) * fSize
                            val tx = when (pageNumPos) {
                                PageNumPos.BOTTOM_CENTER -> baseLx + (visW - lw) * 0.5f
                                PageNumPos.BOTTOM_RIGHT -> baseLx + visW - lw - 28f
                                PageNumPos.TOP_RIGHT -> baseLx + visW - lw - 28f
                            }
                            val ty = when (pageNumPos) {
                                PageNumPos.TOP_RIGHT -> baseLy + visH - 26f
                                else -> baseLy + 20f
                            }
                            cs.saveGraphicsState()
                            cs.setNonStrokingColor(60, 70, 85)
                            cs.beginText()
                            cs.setFont(numFont, fSize)
                            cs.newLineAtOffset(tx, ty)
                            cs.showText(label)
                            cs.endText()
                            cs.restoreGraphicsState()
                        }
                        if (origRot != 0) cs.restoreGraphicsState()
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

    val canSave = readyFile != null && ((watermarkOn && sanitizeAscii(watermarkText).isNotEmpty()) || pageNumOn)

    fun saveOutput() {
        if (!canSave) {
            EprintNotifier.notifyError("Enable watermark or page no.")
            return
        }
        isBusy = true
        busyLabel = "Applying vector overlay..."
        scope.launch(Dispatchers.IO) {
            var out: File? = null
            try {
                out = buildStampedPdfToCache()
                val outName = PdfToolHelper.buildCleanOutputName(fileName, "Watermarked", "pdf")
                val uri = PdfToolHelper.savePdfFileToDownloads(ctx, out, outName)
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintNotifier.notifyPdfSaved(savedUri = uri)
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError("Low memory") }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError("Save failed") }
            } finally {
                try { out?.delete() } catch (_: Exception) {}
            }
        }
    }

    fun shareOutput() {
        if (!canSave) return
        isBusy = true
        busyLabel = "Preparing PDF..."
        scope.launch(Dispatchers.IO) {
            try {
                val out = buildStampedPdfToCache()
                withContext(Dispatchers.Main) {
                    isBusy = false
                    EprintHaptics.confirm(view)
                    EprintShareHelper.shareCacheFile(ctx, out, "application/pdf", "Share Watermarked PDF")
                }
            } catch (_: OutOfMemoryError) {
                System.gc()
                withContext(Dispatchers.Main) { isBusy = false; EprintNotifier.notifyError("Low memory") }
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
            .imePadding()
    ) {
        // ==================== TOP BAR WITH MULTI-PAGE SWITCHER & FIT ====================
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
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
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    EprintLang.t("Page No. & Watermark", "पेज नं. और वॉटरमार्क"),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 14.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    if (readyFile != null) EprintLang.t(
                        "Pg ${pageIdx + 1}/$pageCount • Lossless vector overlay",
                        "पेज ${pageIdx + 1}/$pageCount • लॉसलेस वेक्टर ओवरले"
                    ) else EprintLang.t("Add watermark & page numbers", "वॉटरमार्क और पेज नंबर जोड़ें"),
                    color = Color(0xFF2DD4BF),
                    fontSize = 9.5.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            val rf = readyFile
            if (rf != null) {
                if (zoom > 1.05f) {
                    Surface(
                        onClick = { zoom = 1f; pan = Offset.Zero; EprintHaptics.tick(view) },
                        shape = RoundedCornerShape(7.dp),
                        color = Color(0xFF152A35),
                        border = BorderStroke(1.dp, Color(0xFF2DD4BF))
                    ) {
                        Text(
                            "Fit",
                            color = Color(0xFF2DD4BF),
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 4.dp)
                        )
                    }
                }
                if (pageCount > 1) {
                    Surface(
                        shape = RoundedCornerShape(9.dp),
                        color = Color(0xFF142631),
                        border = BorderStroke(1.dp, Color(0xFF254454))
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { if (!isBusy && pageIdx > 0) loadPreviewPage(rf, pageIdx - 1) },
                                enabled = !isBusy && pageIdx > 0,
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.Default.ChevronLeft,
                                    "Prev",
                                    tint = if (pageIdx > 0) Color.White else Color(0xFF475569),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Text(
                                "${pageIdx + 1}/$pageCount",
                                color = Color(0xFF2DD4BF),
                                fontSize = 10.sp,
                                fontWeight = FontWeight.ExtraBold,
                                modifier = Modifier.padding(horizontal = 2.dp)
                            )
                            IconButton(
                                onClick = { if (!isBusy && pageIdx < pageCount - 1) loadPreviewPage(rf, pageIdx + 1) },
                                enabled = !isBusy && pageIdx < pageCount - 1,
                                modifier = Modifier.size(28.dp)
                            ) {
                                Icon(
                                    Icons.Default.ChevronRight,
                                    "Next",
                                    tint = if (pageIdx < pageCount - 1) Color.White else Color(0xFF475569),
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // ==================== LIVE PREVIEW CANVAS ====================
        Box(
            modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds().background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            val bmp = previewBmp
            if (readyFile == null || bmp == null) {
                PdfEmptyPicker(
                    icon = Icons.Default.TextFields,
                    gradient = listOf(Color(0xFF6366F1), Color(0xFF4F46E5)),
                    heading = EprintLang.t("Watermark & Page Numbers", "वॉटरमार्क और पेज नंबर"),
                    description = EprintLang.t(
                        "Stamp crisp watermarks (-45° to +45° live rotate + full color wheel) and vector page numbers onto every page.",
                        "हर पेज पर शार्प वॉटरमार्क (-45° से +45° लाइव रोटेट + कलर व्हील) और वेक्टर पेज नंबर लगाएँ।"
                    ),
                    onPick = { pdfPicker.launch(arrayOf("application/pdf")) }
                )
            } else {
                val pageAspect = bmp.width.toFloat() / bmp.height.toFloat().coerceAtLeast(1f)
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(14.dp)
                        .pointerInput(pageIdx) {
                            detectTransformGestures { _, panChange, zoomChange, _ ->
                                val nz = (zoom * zoomChange).coerceIn(1f, 4f)
                                zoom = nz
                                val maxPx = ((nz - 1f) * size.width * 0.5f).coerceAtLeast(0f)
                                val maxPy = ((nz - 1f) * size.height * 0.5f).coerceAtLeast(0f)
                                pan = if (nz <= 1.02f) Offset.Zero else Offset(
                                    (pan.x + panChange.x).coerceIn(-maxPx, maxPx),
                                    (pan.y + panChange.y).coerceIn(-maxPy, maxPy)
                                )
                            }
                        }
                        .graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = pan.x, translationY = pan.y),
                    contentAlignment = Alignment.Center
                ) {
                    BoxWithConstraints(
                        modifier = Modifier
                            .aspectRatio(pageAspect)
                            .background(Color.White)
                            .border(1.dp, Color(0xFFCBD5E1))
                    ) {
                        val pageWPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
                        val ptScale = pageWPx / pageWidthPt.coerceAtLeast(100f)
                        val wmScaleSp = with(density) { (wmFontSize * ptScale).toSp() }
                        val numScaleSp = with(density) { (11f * ptScale).coerceAtLeast(7f).toSp() }
                        val padSide = with(density) { (28f * ptScale).coerceAtLeast(5f).toDp() }
                        val padVert = with(density) { (18f * ptScale).coerceAtLeast(5f).toDp() }

                        Image(
                            bitmap = remember(bmp) { bmp.asImageBitmap() },
                            contentDescription = "Watermark preview page ${pageIdx + 1}",
                            contentScale = ContentScale.FillBounds,
                            modifier = Modifier.fillMaxSize()
                        )
                        if (watermarkOn && watermarkText.isNotBlank()) {
                            Box(
                                modifier = Modifier.fillMaxSize().clipToBounds()
                            ) {
                                Text(
                                    sanitizeAscii(watermarkText).ifEmpty { watermarkText },
                                    color = Color(wmColorArgb).copy(alpha = wmOpacity),
                                    fontFamily = wmPreviewFontFamily,
                                    fontSize = wmScaleSp,
                                    fontWeight = FontWeight.Normal,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Visible,
                                    modifier = Modifier
                                        .layout { measurable, c ->
                                            val p = measurable.measure(
                                                Constraints(
                                                    minWidth = 0,
                                                    minHeight = 0,
                                                    maxWidth = Constraints.Infinity,
                                                    maxHeight = Constraints.Infinity
                                                )
                                            )
                                            layout(c.maxWidth, c.maxHeight) {
                                                val x = (c.maxWidth * wmPosX - p.width * 0.5f).roundToInt()
                                                val y = (c.maxHeight * wmPosY - p.height * 0.5f).roundToInt()
                                                p.placeRelative(x, y)
                                            }
                                        }
                                        .graphicsLayer(rotationZ = -wmAngleDeg)
                                )
                            }
                        }
                        if (pageNumOn) {
                            val numLbl = when (pageNumFmt) {
                                PageNumFmt.SIMPLE -> "${pageIdx + 1}"
                                PageNumFmt.OF_TOTAL -> "${pageIdx + 1} / $pageCount"
                                PageNumFmt.PAGE_PREFIX -> "Page ${pageIdx + 1}"
                            }
                            val align = when (pageNumPos) {
                                PageNumPos.BOTTOM_CENTER -> Alignment.BottomCenter
                                PageNumPos.BOTTOM_RIGHT -> Alignment.BottomEnd
                                PageNumPos.TOP_RIGHT -> Alignment.TopEnd
                            }
                            Text(
                                numLbl,
                                color = Color(60, 70, 85),
                                fontSize = numScaleSp,
                                fontWeight = FontWeight.Normal,
                                modifier = Modifier
                                    .align(align)
                                    .padding(horizontal = padSide, vertical = padVert)
                            )
                        }
                    }
                }
            }
            if (isBusy) PdfBusyPill(busyLabel)
        }

        // ==================== CANVA-STYLE POPUP STRIP (ABOVE ICON BAR) ====================
        if (readyFile != null && activePanel != WmToolPanel.NONE) {
            Surface(
                color = Color(0xFF102029),
                border = BorderStroke(0.6.dp, Color(0xFF284656)),
                modifier = Modifier.fillMaxWidth()
            ) {
                when (activePanel) {
                    WmToolPanel.TEXT -> {
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Watermark Text", color = Color(0xFF94A3B8), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                Surface(
                                    onClick = { watermarkOn = !watermarkOn; EprintHaptics.tick(view) },
                                    shape = RoundedCornerShape(7.dp),
                                    color = if (watermarkOn) Color(0xFF0F766E) else Color(0xFF1E293B),
                                    border = BorderStroke(1.dp, if (watermarkOn) Color(0xFF2DD4BF) else Color(0xFF475569))
                                ) {
                                    Text(if (watermarkOn) "ON" else "OFF", color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp))
                                }
                                Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable { activePanel = WmToolPanel.NONE })
                            }
                            OutlinedTextField(
                                value = watermarkText,
                                onValueChange = { watermarkText = it.take(36); if (!watermarkOn && it.isNotBlank()) watermarkOn = true },
                                placeholder = { Text("Type watermark (English)...", color = Color(0xFF64748B), fontSize = 12.sp) },
                                singleLine = true,
                                trailingIcon = {
                                    if (watermarkText.isNotEmpty()) {
                                        IconButton(onClick = { watermarkText = ""; EprintHaptics.tick(view) }, modifier = Modifier.size(24.dp)) {
                                            Icon(Icons.Default.Close, "Clear", tint = Color(0xFF94A3B8), modifier = Modifier.size(16.dp))
                                        }
                                    }
                                },
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White,
                                    focusedBorderColor = Color(0xFF2DD4BF),
                                    unfocusedBorderColor = Color(0xFF335769),
                                    cursorColor = Color(0xFF2DD4BF)
                                ),
                                modifier = Modifier.fillMaxWidth()
                            )
                            if (hasNonAscii) {
                                Text("English letters & numbers only for vector font", color = Color(0xFFFBBF24), fontSize = 9.5.sp)
                            }
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                wmTextPresets.forEach { preset ->
                                    val isSel = watermarkText.equals(preset, ignoreCase = true)
                                    Surface(
                                        onClick = { watermarkText = preset; watermarkOn = true; EprintHaptics.tick(view) },
                                        shape = RoundedCornerShape(14.dp),
                                        color = if (isSel) Color(0xFF0D9488) else Color(0xFF1A313D),
                                        border = BorderStroke(1.dp, if (isSel) Color(0xFF2DD4BF) else Color(0xFF2B4C5E))
                                    ) {
                                        Text(preset, color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp))
                                    }
                                }
                            }
                        }
                    }

                    WmToolPanel.ROTATE -> {
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Rotate", color = Color(0xFF94A3B8), fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                                listOf(-45f, 0f, 45f).forEach { snap ->
                                    val isSel = abs(wmAngleDeg - snap) < 0.5f
                                    Surface(
                                        onClick = { wmAngleDeg = snap; EprintHaptics.tick(view) },
                                        shape = RoundedCornerShape(7.dp),
                                        color = if (isSel) Color(0xFF7C3AED) else Color(0xFF1A313D),
                                        border = BorderStroke(1.dp, if (isSel) Color(0xFFC4B5FD) else Color(0xFF2B4C5E))
                                    ) {
                                        val lbl = if (snap > 0f) "+${snap.roundToInt()}°" else "${snap.roundToInt()}°"
                                        Text(lbl, color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                                    }
                                }
                                Spacer(Modifier.weight(1f))
                                val degStr = if (wmAngleDeg.roundToInt() > 0) "+${wmAngleDeg.roundToInt()}°" else "${wmAngleDeg.roundToInt()}°"
                                Text(degStr, color = Color(0xFFC4B5FD), fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
                                Spacer(Modifier.width(4.dp))
                                Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable { activePanel = WmToolPanel.NONE })
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                WmStepCircle("-") { wmAngleDeg = (wmAngleDeg - 1f).coerceIn(-45f, 45f); EprintHaptics.tick(view) }
                                Text("-45°", color = Color(0xFF94A3B8), fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                WmSlimSlider(
                                    value = wmAngleDeg,
                                    valueRange = -45f..45f,
                                    activeColor = Color(0xFF8B5CF6),
                                    showCenterTick = true,
                                    onValueChange = { raw ->
                                        wmAngleDeg = if (abs(raw) < 1.2f) 0f else raw
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                Text("+45°", color = Color(0xFF94A3B8), fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                WmStepCircle("+") { wmAngleDeg = (wmAngleDeg + 1f).coerceIn(-45f, 45f); EprintHaptics.tick(view) }
                            }
                        }
                    }

                    WmToolPanel.COLOR -> {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Text("Color", color = Color(0xFF94A3B8), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            Row(
                                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                WmRainbowPlusCircle { showColorWheel = true; EprintHaptics.tick(view) }
                                wmPresetColors.forEach { argb ->
                                    val isSel = wmColorArgb == argb
                                    Box(
                                        modifier = Modifier
                                            .size(30.dp)
                                            .clip(CircleShape)
                                            .background(Color(argb))
                                            .border(
                                                if (isSel) 2.5.dp else 1.dp,
                                                if (isSel) Color(0xFF2DD4BF) else Color.White.copy(alpha = 0.45f),
                                                CircleShape
                                            )
                                            .clickable { wmColorArgb = argb; EprintHaptics.tick(view) }
                                    )
                                }
                            }
                            Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable { activePanel = WmToolPanel.NONE })
                        }
                    }

                    WmToolPanel.OPACITY -> {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("Fade", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            WmStepCircle("-") { wmOpacity = (wmOpacity - 0.05f).coerceIn(0.05f, 0.90f); EprintHaptics.tick(view) }
                            WmSlimSlider(
                                value = wmOpacity,
                                valueRange = 0.05f..0.90f,
                                activeColor = Color(0xFF22D3EE),
                                onValueChange = { wmOpacity = it },
                                modifier = Modifier.weight(1f)
                            )
                            WmStepCircle("+") { wmOpacity = (wmOpacity + 0.05f).coerceIn(0.05f, 0.90f); EprintHaptics.tick(view) }
                            Text("${(wmOpacity * 100).roundToInt()}%", color = Color(0xFF22D3EE), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(34.dp), textAlign = TextAlign.End)
                            Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable { activePanel = WmToolPanel.NONE })
                        }
                    }

                    WmToolPanel.POSITION -> {
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text("Move", color = Color(0xFF94A3B8), fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                                listOf(
                                    Triple("Top", 0.5f, 0.14f),
                                    Triple("Center", 0.5f, 0.5f),
                                    Triple("Bottom", 0.5f, 0.86f),
                                    Triple("Left", 0.24f, 0.5f),
                                    Triple("Right", 0.76f, 0.5f)
                                ).forEach { (lbl, px, py) ->
                                    val isSel = abs(wmPosX - px) < 0.02f && abs(wmPosY - py) < 0.02f
                                    Surface(
                                        onClick = { wmPosX = px; wmPosY = py; EprintHaptics.tick(view) },
                                        shape = RoundedCornerShape(7.dp),
                                        color = if (isSel) Color(0xFF0D9488) else Color(0xFF1A313D),
                                        border = BorderStroke(1.dp, if (isSel) Color(0xFF2DD4BF) else Color(0xFF2B4C5E))
                                    ) {
                                        Text(lbl, color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp))
                                    }
                                }
                                Spacer(Modifier.weight(1f))
                                Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable { activePanel = WmToolPanel.NONE })
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("L/R", color = Color(0xFF94A3B8), fontSize = 9.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(24.dp))
                                WmStepCircle("-") { wmPosX = (wmPosX - 0.03f).coerceIn(0.08f, 0.92f); EprintHaptics.tick(view) }
                                WmSlimSlider(
                                    value = wmPosX,
                                    valueRange = 0.08f..0.92f,
                                    activeColor = Color(0xFF14B8A6),
                                    showCenterTick = true,
                                    onValueChange = { wmPosX = if (abs(it - 0.5f) < 0.015f) 0.5f else it },
                                    modifier = Modifier.weight(1f)
                                )
                                WmStepCircle("+") { wmPosX = (wmPosX + 0.03f).coerceIn(0.08f, 0.92f); EprintHaptics.tick(view) }
                                Text("${(wmPosX * 100).roundToInt()}%", color = Color(0xFF2DD4BF), fontSize = 9.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(30.dp), textAlign = TextAlign.End)
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("U/D", color = Color(0xFF94A3B8), fontSize = 9.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(24.dp))
                                WmStepCircle("-") { wmPosY = (wmPosY - 0.03f).coerceIn(0.06f, 0.94f); EprintHaptics.tick(view) }
                                WmSlimSlider(
                                    value = wmPosY,
                                    valueRange = 0.06f..0.94f,
                                    activeColor = Color(0xFF2DD4BF),
                                    showCenterTick = true,
                                    onValueChange = { wmPosY = if (abs(it - 0.5f) < 0.015f) 0.5f else it },
                                    modifier = Modifier.weight(1f)
                                )
                                WmStepCircle("+") { wmPosY = (wmPosY + 0.03f).coerceIn(0.06f, 0.94f); EprintHaptics.tick(view) }
                                Text("${(wmPosY * 100).roundToInt()}%", color = Color(0xFF2DD4BF), fontSize = 9.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(30.dp), textAlign = TextAlign.End)
                            }
                        }
                    }

                    WmToolPanel.SIZE -> {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text("Size", color = Color(0xFF94A3B8), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            WmStepCircle("-") { wmFontSize = (wmFontSize - 2f).coerceIn(14f, 120f); EprintHaptics.tick(view) }
                            WmSlimSlider(
                                value = wmFontSize,
                                valueRange = 14f..120f,
                                activeColor = Color(0xFFF59E0B),
                                onValueChange = { wmFontSize = it },
                                modifier = Modifier.weight(1f)
                            )
                            WmStepCircle("+") { wmFontSize = (wmFontSize + 2f).coerceIn(14f, 120f); EprintHaptics.tick(view) }
                            Text("${wmFontSize.roundToInt()}", color = Color(0xFFFDE047), fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(28.dp), textAlign = TextAlign.End)
                            Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable { activePanel = WmToolPanel.NONE })
                        }
                    }

                    WmToolPanel.PAGE_NO -> {
                        Column(
                            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Page Number", color = Color(0xFF94A3B8), fontSize = 10.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                                Surface(
                                    onClick = { pageNumOn = !pageNumOn; EprintHaptics.tick(view) },
                                    shape = RoundedCornerShape(7.dp),
                                    color = if (pageNumOn) Color(0xFF0F766E) else Color(0xFF1E293B),
                                    border = BorderStroke(1.dp, if (pageNumOn) Color(0xFF2DD4BF) else Color(0xFF475569))
                                ) {
                                    Text(if (pageNumOn) "ON" else "OFF", color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp))
                                }
                                Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable { activePanel = WmToolPanel.NONE })
                            }
                            if (pageNumOn) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    PageNumPos.entries.forEach { pos ->
                                        val sel = pageNumPos == pos
                                        Surface(
                                            onClick = { pageNumPos = pos; EprintHaptics.tick(view) },
                                            shape = RoundedCornerShape(7.dp),
                                            color = if (sel) Color(0xFF0284C7) else Color(0xFF152A35),
                                            border = BorderStroke(1.dp, if (sel) Color(0xFF7DD3FC) else Color(0xFF284656)),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Box(Modifier.padding(vertical = 5.dp), contentAlignment = Alignment.Center) {
                                                Text(pos.label, color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                                            }
                                        }
                                    }
                                    PageNumFmt.entries.forEach { fmt ->
                                        val sel = pageNumFmt == fmt
                                        Surface(
                                            onClick = { pageNumFmt = fmt; EprintHaptics.tick(view) },
                                            shape = RoundedCornerShape(7.dp),
                                            color = if (sel) Color(0xFFF59E0B) else Color(0xFF152A35),
                                            border = BorderStroke(1.dp, if (sel) Color(0xFFFDE68A) else Color(0xFF284656)),
                                            modifier = Modifier.weight(0.9f)
                                        ) {
                                            Box(Modifier.padding(vertical = 5.dp), contentAlignment = Alignment.Center) {
                                                Text(fmt.label, color = if (sel) Color(0xFF1C1917) else Color.White, fontSize = 9.sp, fontWeight = FontWeight.ExtraBold)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    WmToolPanel.PAGES -> {
                        val rf = readyFile
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Text("Page", color = Color(0xFF94A3B8), fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                            Row(
                                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                for (i in 0 until pageCount) {
                                    val isCur = i == pageIdx
                                    Surface(
                                        onClick = { if (rf != null && !isBusy && i != pageIdx) loadPreviewPage(rf, i) },
                                        shape = RoundedCornerShape(8.dp),
                                        color = if (isCur) Color(0xFFDB2777) else Color(0xFF152A35),
                                        border = BorderStroke(1.dp, if (isCur) Color(0xFFF9A8D4) else Color(0xFF284656))
                                    ) {
                                        Text(
                                            "${i + 1}",
                                            color = Color.White,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 5.dp)
                                        )
                                    }
                                }
                            }
                            Icon(Icons.Default.Check, "Done", tint = Color(0xFF2DD4BF), modifier = Modifier.size(20.dp).clickable { activePanel = WmToolPanel.NONE })
                        }
                    }

                    WmToolPanel.NONE -> {}
                }
            }
        }

        // ==================== CANVA-STYLE SCROLLABLE ICON BAR + FIXED SAVE ROW ====================
        if (readyFile != null) {
            Column(modifier = Modifier.fillMaxWidth().background(Color(0xFF0C1820))) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    WmToolIcon(Icons.Default.TextFields, "Text", Color(0xFF0D9488), activePanel == WmToolPanel.TEXT) {
                        activePanel = if (activePanel == WmToolPanel.TEXT) WmToolPanel.NONE else WmToolPanel.TEXT
                        EprintHaptics.tick(view)
                    }
                    WmToolIcon(Icons.Default.OpenWith, "Position", Color(0xFF14B8A6), activePanel == WmToolPanel.POSITION) {
                        activePanel = if (activePanel == WmToolPanel.POSITION) WmToolPanel.NONE else WmToolPanel.POSITION
                        EprintHaptics.tick(view)
                    }
                    WmToolIcon(Icons.Default.RotateRight, "Rotate", Color(0xFF8B5CF6), activePanel == WmToolPanel.ROTATE) {
                        activePanel = if (activePanel == WmToolPanel.ROTATE) WmToolPanel.NONE else WmToolPanel.ROTATE
                        EprintHaptics.tick(view)
                    }
                    WmToolIcon(Icons.Default.Palette, "Colour", Color(0xFFEC4899), activePanel == WmToolPanel.COLOR, rainbow = true) {
                        activePanel = if (activePanel == WmToolPanel.COLOR) WmToolPanel.NONE else WmToolPanel.COLOR
                        EprintHaptics.tick(view)
                    }
                    WmToolIcon(Icons.Default.Opacity, "Fade", Color(0xFF06B6D4), activePanel == WmToolPanel.OPACITY) {
                        activePanel = if (activePanel == WmToolPanel.OPACITY) WmToolPanel.NONE else WmToolPanel.OPACITY
                        EprintHaptics.tick(view)
                    }
                    WmToolIcon(Icons.Default.FormatSize, "Size", Color(0xFFF59E0B), activePanel == WmToolPanel.SIZE) {
                        activePanel = if (activePanel == WmToolPanel.SIZE) WmToolPanel.NONE else WmToolPanel.SIZE
                        EprintHaptics.tick(view)
                    }
                    WmToolIcon(Icons.Default.FormatListNumbered, "Page No.", Color(0xFF0284C7), activePanel == WmToolPanel.PAGE_NO) {
                        activePanel = if (activePanel == WmToolPanel.PAGE_NO) WmToolPanel.NONE else WmToolPanel.PAGE_NO
                        EprintHaptics.tick(view)
                    }
                    if (pageCount > 1) {
                        WmToolIcon(Icons.Default.FindInPage, "Pages", Color(0xFFDB2777), activePanel == WmToolPanel.PAGES) {
                            activePanel = if (activePanel == WmToolPanel.PAGES) WmToolPanel.NONE else WmToolPanel.PAGES
                            EprintHaptics.tick(view)
                        }
                    }
                    WmToolIcon(
                        if (watermarkOn) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                        if (watermarkOn) "WM ON" else "WM OFF",
                        if (watermarkOn) Color(0xFF10B981) else Color(0xFF64748B),
                        watermarkOn
                    ) {
                        watermarkOn = !watermarkOn
                        EprintHaptics.tick(view)
                    }
                }

                // Bottom File / Save PDF / Share row (exact same layout & position!)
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
                        enabled = !isBusy && canSave,
                        shape = RoundedCornerShape(9.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                        modifier = Modifier.weight(1f).height(38.dp)
                    ) {
                        Icon(Icons.Default.Download, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Save PDF", fontSize = 12.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Surface(
                        onClick = { if (!isBusy && canSave) shareOutput() },
                        shape = RoundedCornerShape(9.dp),
                        color = if (canSave) Color(0xFF1A3A4A) else Color(0xFF152A35),
                        border = BorderStroke(1.dp, if (canSave) Color(0xFF2DD4BF) else Color(0xFF284656)),
                        modifier = Modifier.size(38.dp)
                    ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Share, "Share", tint = if (canSave) Color(0xFF2DD4BF) else Color(0xFF64748B), modifier = Modifier.size(18.dp)) } }
                }
            }
        }
    }

    if (showColorWheel) {
        WmColorWheelDialog(
            initialColor = wmColorArgb,
            onDismiss = { showColorWheel = false },
            onConfirm = { picked ->
                wmColorArgb = picked
                showColorWheel = false
                EprintHaptics.confirm(view)
            }
        )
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

// ==================== CANVA-STYLE COMPACT UI COMPONENTS ====================

@Composable
private fun WmToolIcon(
    icon: ImageVector,
    label: String,
    accent: Color,
    active: Boolean,
    rainbow: Boolean = false,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(CircleShape)
                .then(
                    if (rainbow && !active) {
                        Modifier
                            .background(Color.White)
                            .border(
                                2.5.dp,
                                Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)),
                                CircleShape
                            )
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
        Text(
            label,
            color = if (active) Color(0xFF2DD4BF) else Color(0xFFE2E8F0),
            fontSize = 9.5.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
private fun WmRainbowPlusCircle(onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(CircleShape)
            .background(Color.White)
            .border(
                3.dp,
                Brush.sweepGradient(listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red)),
                CircleShape
            )
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(Icons.Default.Add, "Custom color", tint = Color(0xFF0F172A), modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun WmStepCircle(symbol: String, onClick: () -> Unit) {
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
private fun WmSlimSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    activeColor: Color,
    showCenterTick: Boolean = false,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val span = (valueRange.endInclusive - valueRange.start).coerceAtLeast(0.0001f)
    val frac = ((value - valueRange.start) / span).coerceIn(0f, 1f)
    val latestOnChange by rememberUpdatedState(onValueChange)
    Canvas(
        modifier = modifier
            .height(26.dp)
            .pointerInput(valueRange.start, valueRange.endInclusive) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val pad = 8.dp.toPx()
                    fun emit(x: Float) {
                        val usable = (size.width - pad * 2f).coerceAtLeast(1f)
                        val f = ((x - pad) / usable).coerceIn(0f, 1f)
                        latestOnChange(valueRange.start + f * span)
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
        if (showCenterTick) {
            val midX = pad + trackW * 0.5f
            drawLine(activeColor, Offset(midX, cy), Offset(thumbX, cy), trackH, cap = StrokeCap.Round)
            drawLine(Color(0xFFCBD5E1), Offset(midX, cy - 6.dp.toPx()), Offset(midX, cy + 6.dp.toPx()), 1.5.dp.toPx(), cap = StrokeCap.Round)
        } else {
            drawLine(activeColor, Offset(pad, cy), Offset(thumbX, cy), trackH, cap = StrokeCap.Round)
        }
        drawCircle(Color.White, radius = 7.5.dp.toPx(), center = Offset(thumbX, cy))
        drawCircle(activeColor, radius = 7.5.dp.toPx(), center = Offset(thumbX, cy), style = Stroke(2.dp.toPx()))
    }
}

@Composable
private fun WmColorWheelDialog(
    initialColor: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit
) {
    val startHsv = remember { val h = FloatArray(3); AndroidColor.colorToHSV(initialColor, h); h }
    var hue by remember { mutableFloatStateOf(startHsv[0]) }
    var sat by remember { mutableFloatStateOf(startHsv[1]) }
    var value by remember { mutableFloatStateOf(startHsv[2]) }
    val currentArgb = AndroidColor.HSVToColor(floatArrayOf(hue, sat, value))
    var hexInput by remember { mutableStateOf(wmToHex(initialColor)) }

    LaunchedEffect(hue, sat, value) {
        hexInput = wmToHex(AndroidColor.HSVToColor(floatArrayOf(hue, sat, value)))
    }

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
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color(0xFF102029),
                border = BorderStroke(1.5.dp, Color(0xFF2DD4BF)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    Modifier.padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Box(Modifier.size(44.dp).clip(CircleShape).background(Color(currentArgb)).border(2.dp, Color.White, CircleShape))
                    OutlinedTextField(
                        value = hexInput,
                        onValueChange = { raw ->
                            hexInput = raw
                            wmParseHex(raw)?.let { parsed ->
                                val h = FloatArray(3); AndroidColor.colorToHSV(parsed, h)
                                hue = h[0]; sat = h[1]; value = h[2]
                            }
                        },
                        label = { Text("Hex Code", color = Color(0xFF2DD4BF), fontSize = 10.sp) },
                        singleLine = true,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color(0xFF2DD4BF),
                            unfocusedBorderColor = Color(0xFF335769)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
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
                        drawCircle(
                            brush = Brush.sweepGradient(
                                colors = listOf(Color.Red, Color.Yellow, Color.Green, Color.Cyan, Color.Blue, Color.Magenta, Color.Red),
                                center = Offset(cx, cy)
                            ),
                            radius = r,
                            center = Offset(cx, cy)
                        )
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(Color.White, Color.Transparent),
                                center = Offset(cx, cy),
                                radius = r
                            ),
                            radius = r,
                            center = Offset(cx, cy)
                        )
                        val selRad = (hue * PI / 180.0).toFloat()
                        val sx = cx + cos(selRad) * sat * r; val sy = cy + sin(selRad) * sat * r
                        drawCircle(Color.White, radius = 9f, center = Offset(sx, sy), style = Stroke(3.5f))
                        drawCircle(Color.Black, radius = 11f, center = Offset(sx, sy), style = Stroke(1.5f))
                    }
                    Column(Modifier.fillMaxWidth()) {
                        Text("Saturation", color = Color(0xFF94A3B8), fontSize = 10.sp)
                        WmSlimSlider(
                            value = sat,
                            valueRange = 0f..1f,
                            activeColor = Color(AndroidColor.HSVToColor(floatArrayOf(hue, 1f, 1f))),
                            onValueChange = { sat = it },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Column(Modifier.fillMaxWidth()) {
                        Text("Brightness", color = Color(0xFF94A3B8), fontSize = 10.sp)
                        WmSlimSlider(
                            value = value,
                            valueRange = 0f..1f,
                            activeColor = Color(0xFF2DD4BF),
                            onValueChange = { value = it },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
                            Text("CANCEL", color = Color(0xFFCBD5E1), fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = { onConfirm(currentArgb) },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("OK", fontWeight = FontWeight.ExtraBold)
                        }
                    }
                }
            }
        }
    }
}
