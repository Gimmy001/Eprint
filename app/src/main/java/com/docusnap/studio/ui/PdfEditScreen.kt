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
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.min
import kotlin.math.roundToInt

private enum class EditFontFamily(val label: String) {
    SANS("Sans"),
    SERIF("Serif"),
    MONO("Mono")
}

private enum class EditTextAlign(val label: String, val androidAlign: Layout.Alignment) {
    LEFT("L", Layout.Alignment.ALIGN_NORMAL),
    CENTER("C", Layout.Alignment.ALIGN_CENTER),
    RIGHT("R", Layout.Alignment.ALIGN_OPPOSITE)
}

private enum class PatchDragHandle { NONE, TL, TR, BR, BL, T, B, L, R, MOVE }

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
    val fontSizeSp: Float = 13f, // scaled relative to PDF page height
    val fontFamily: EditFontFamily = EditFontFamily.SANS,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val align: EditTextAlign = EditTextAlign.LEFT
)

// ==================== STRONG OFFLINE GOV ID AI GUARD ====================

private val govPanRegex = Regex("\\b[A-Z]{5}[0-9]{4}[A-Z]\\b")
private val govAadhaarNumRegex = Regex("\\b\\d{4}[\\s-]?\\d{4}[\\s-]?\\d{4}\\b")
private val govVidRegex = Regex("\\bVID\\s*:?\\s*\\d{4}[\\s-]?\\d{4}[\\s-]?\\d{4}[\\s-]?\\d{4}\\b")
private val govEpicRegex = Regex("\\b[A-Z]{3}[0-9]{7}\\b")

private fun checkTextForGovId(raw: String): String? {
    if (raw.isBlank()) return null
    val upper = raw.uppercase(Locale.US)

    // 1. Aadhaar clues
    val hasAadhaarWord = upper.contains("UIDAI") ||
        upper.contains("UNIQUE IDENTIFICATION") ||
        upper.contains("AADHAAR") ||
        upper.contains("AADHAR") ||
        upper.contains("MERA AADHAAR") ||
        upper.contains("MY AADHAAR") ||
        raw.contains("आधार") ||
        raw.contains("विशिष्ट पहचान")
    if (hasAadhaarWord || govVidRegex.containsMatchIn(upper)) {
        return "Aadhaar Card"
    }
    if (govAadhaarNumRegex.containsMatchIn(upper) &&
        (upper.contains("GOVT. OF INDIA") || upper.contains("GOVERNMENT OF INDIA") || raw.contains("भारत सरकार") || upper.contains("DOB"))
    ) {
        return "Aadhaar Card"
    }

    // 2. PAN clues
    val hasPanWord = upper.contains("INCOME TAX DEPARTMENT") ||
        upper.contains("PERMANENT ACCOUNT NUMBER") ||
        upper.contains("E-PAN") ||
        raw.contains("आयकर विभाग") ||
        raw.contains("स्थायी लेखा संख्या")
    if (hasPanWord || govPanRegex.containsMatchIn(upper)) {
        return "PAN Card"
    }

    // 3. Voter ID / e-EPIC clues
    val hasVoterWord = upper.contains("ELECTION COMMISSION OF INDIA") ||
        upper.contains("E-EPIC") ||
        upper.contains("ELECTOR PHOTO IDENTITY") ||
        raw.contains("निर्वाचन आयोग") ||
        raw.contains("मतदाता")
    if (hasVoterWord || (govEpicRegex.containsMatchIn(upper) && (upper.contains("ELECTOR") || upper.contains("VOTER") || upper.contains("EPIC")))) {
        return "Voter ID (EPIC)"
    }

    // 4. Driving Licence / Passport clues
    if (upper.contains("DRIVING LICENCE") || upper.contains("DRIVING LICENSE") ||
        upper.contains("PARIVAHAN") || upper.contains("MINISTRY OF ROAD TRANSPORT") ||
        raw.contains("ड्राइविंग लाइसेंस")
    ) {
        return "Driving Licence"
    }
    if (upper.contains("REPUBLIC OF INDIA") && upper.contains("PASSPORT") ||
        upper.contains("MINISTRY OF EXTERNAL AFFAIRS")
    ) {
        return "Passport"
    }

    return null
}

private suspend fun scanBitmapOcr(bmp: Bitmap): String = suspendCancellableCoroutine { cont ->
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

/**
 * Multi-layer Offline Gov ID Guard:
 * 1) PDFBox embedded text scan across ALL pages.
 * 2) ML Kit OCR scan on rendered page bitmap (blocks scanned/image-only IDs).
 * 3) ML Kit QR/Barcode scan (blocks secure Aadhaar/PAN/e-EPIC QR cards).
 * Returns detected ID label (e.g. "Aadhaar Card") or null if safe to edit.
 */
private suspend fun detectGovIdDocument(pdfFile: File, pageCount: Int): String? {
    // Layer 1: Fast vector text extraction across ALL pages
    try {
        PDDocument.load(pdfFile).use { doc ->
            val stripper = PDFTextStripper()
            val allText = stripper.getText(doc)
            checkTextForGovId(allText)?.let { return it }
        }
    } catch (_: Exception) {}

    // Layer 2 & 3: OCR + QR scan on up to first 3 pages (catches scanned/image-only PDFs!)
    val scanPages = minOf(pageCount, 3)
    for (p in 0 until scanPages) {
        val bmp = PdfToolHelper.renderPage(pdfFile, p, maxSide = 1400, forPrint = true) ?: continue
        try {
            val qrHit = scanBitmapQrForGovId(bmp)
            if (qrHit != null) return qrHit
            val ocrText = scanBitmapOcr(bmp)
            checkTextForGovId(ocrText)?.let { return it }
        } finally {
            bmp.recycle()
        }
    }
    return null
}

// ==================== AUTO BACKGROUND COLOR SAMPLER ====================

/** Sample median perimeter color right around the patch box so patch blends cleanly onto any row/paper shade. */
private fun sampleSurroundingBgColor(bmp: Bitmap, l: Float, t: Float, r: Float, b: Float): Int {
    val w = bmp.width
    val h = bmp.height
    if (w < 8 || h < 8) return AndroidColor.WHITE

    val x0 = (l * w).roundToInt().coerceIn(0, w - 1)
    val y0 = (t * h).roundToInt().coerceIn(0, h - 1)
    val x1 = (r * w).roundToInt().coerceIn(0, w - 1)
    val y1 = (b * h).roundToInt().coerceIn(0, h - 1)
    val pad = 4

    val rs = mutableListOf<Int>()
    val gs = mutableListOf<Int>()
    val bs = mutableListOf<Int>()
    fun grab(px: Int, py: Int) {
        val sx = px.coerceIn(0, w - 1)
        val sy = py.coerceIn(0, h - 1)
        val c = bmp.getPixel(sx, sy)
        rs.add((c shr 16) and 0xFF)
        gs.add((c shr 8) and 0xFF)
        bs.add(c and 0xFF)
    }

    val stepsX = 8
    val stepsY = 6
    for (i in 0..stepsX) {
        val px = x0 + ((x1 - x0) * i / stepsX)
        grab(px, y0 - pad)
        grab(px, y1 + pad)
    }
    for (i in 0..stepsY) {
        val py = y0 + ((y1 - y0) * i / stepsY)
        grab(x0 - pad, py)
        grab(x1 + pad, py)
    }
    if (rs.isEmpty()) return AndroidColor.WHITE
    rs.sort(); gs.sort(); bs.sort()
    val mid = rs.size / 2
    return AndroidColor.rgb(rs[mid], gs[mid], bs[mid])
}

/** Render crisp high-DPI patch + Hindi/English/Math text bitmap using Android Noto/System font. */
private fun renderPatchOverlayBitmap(patch: PdfTextPatch, targetW: Int, targetH: Int): Bitmap {
    val w = targetW.coerceAtLeast(32)
    val h = targetH.coerceAtLeast(24)
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val cv = AndroidCanvas(bmp)
    if (patch.useBgPatch) {
        cv.drawColor(patch.bgColor)
    }
    if (patch.text.isNotEmpty()) {
        val baseFamily = when (patch.fontFamily) {
            EditFontFamily.SANS -> Typeface.SANS_SERIF
            EditFontFamily.SERIF -> Typeface.SERIF
            EditFontFamily.MONO -> Typeface.MONOSPACE
        }
        val style = when {
            patch.isBold && patch.isItalic -> Typeface.BOLD_ITALIC
            patch.isBold -> Typeface.BOLD
            patch.isItalic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        val padX = (w * 0.04f).coerceIn(4f, 20f)
        val padY = (h * 0.06f).coerceIn(2f, 14f)
        val usableW = (w - padX * 2f).roundToInt().coerceAtLeast(16)
        val tp = TextPaint(AndroidPaint.ANTI_ALIAS_FLAG or AndroidPaint.SUBPIXEL_TEXT_FLAG).apply {
            color = patch.textColor
            typeface = Typeface.create(baseFamily, style)
            // Scale relative to 300 DPI A4 (~3508px tall)
            textSize = (patch.fontSizeSp * 3.8f).coerceIn(14f, h.toFloat() * 0.92f)
        }
        val layout = StaticLayout.Builder.obtain(patch.text, 0, patch.text.length, tp, usableW)
            .setAlignment(patch.align.androidAlign)
            .setLineSpacing(0f, 1.08f)
            .setIncludePad(false)
            .build()
        val drawY = ((h - layout.height) * 0.5f).coerceAtLeast(padY)
        cv.save()
        cv.translate(padX, drawY)
        layout.draw(cv)
        cv.restore()
    }
    return bmp
}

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

    // Patches across all pages
    val patches = remember { mutableStateListOf<PdfTextPatch>() }
    val undoStack = remember { mutableStateListOf<List<PdfTextPatch>>() }
    var selectedId by remember { mutableStateOf<Long?>(null) }
    var nextPatchId by remember { mutableLongStateOf(1L) }

    // Dialogs
    var lockedTempFile by remember { mutableStateOf<File?>(null) }
    var showUnlockDialog by remember { mutableStateOf(false) }
    var unlockError by remember { mutableStateOf<String?>(null) }
    var blockedGovIdReason by remember { mutableStateOf<String?>(null) }
    var showTextEditor by remember { mutableStateOf(false) }

    var drawerExpanded by remember { mutableStateOf(true) }
    var isBusy by remember { mutableStateOf(false) }
    var busyLabel by remember { mutableStateOf("") }

    var zoom by remember { mutableFloatStateOf(1f) }
    var pan by remember { mutableStateOf(Offset.Zero) }

    fun pushUndo() {
        if (undoStack.size >= 25) undoStack.removeAt(0)
        undoStack.add(patches.toList())
    }

    fun updateSelected(transform: (PdfTextPatch) -> PdfTextPatch) {
        val sid = selectedId ?: return
        val idx = patches.indexOfFirst { it.id == sid }
        if (idx >= 0) patches[idx] = transform(patches[idx])
    }

    fun addNewPatch(withText: Boolean) {
        val bmp = pageBmp ?: return
        pushUndo()
        val l = 0.16f; val t = 0.36f; val r = 0.72f; val b = 0.44f
        val detectedBg = sampleSurroundingBgColor(bmp, l, t, r, b)
        val newP = PdfTextPatch(
            id = nextPatchId++,
            pageIndex = pageIdx,
            left = l, top = t, right = r, bottom = b,
            text = if (withText) "" else "",
            bgColor = detectedBg,
            useBgPatch = true
        )
        patches.add(newP)
        selectedId = newP.id
        EprintHaptics.tick(view)
        if (withText) showTextEditor = true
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
                    zoom = 1f; pan = Offset.Zero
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

                // CRITICAL: Offline Gov ID Guard runs BEFORE editor opens!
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
                    selectedId = null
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
                    val mb = page.mediaBox
                    val pw = mb.width
                    val ph = mb.height
                    val xPt = pw * p.left
                    val wPt = pw * (p.right - p.left)
                    val hPt = ph * (p.bottom - p.top)
                    val yPt = ph * (1f - p.bottom) // PDF Y-axis starts from bottom!
                    // Render overlay bitmap at crisp 300 DPI equivalent (pw pt * 300 / 72)
                    val scalePx = 300f / 72f
                    val ovBmp = renderPatchOverlayBitmap(
                        p,
                        (wPt * scalePx).roundToInt().coerceIn(32, 2480),
                        (hPt * scalePx).roundToInt().coerceIn(24, 2480)
                    )
                    try {
                        val pdImg = LosslessFactory.createFromImage(doc, ovBmp)
                        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
                            cs.drawImage(pdImg, xPt, yPt, wPt, hPt)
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

    val pagePatches = patches.filter { it.pageIndex == pageIdx }
    val selectedPatch = patches.firstOrNull { it.id == selectedId }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A141A))
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        PdfToolTopBar(
            title = "Edit PDF (Text & Patch)",
            subtitle = if (readyFile != null) {
                "Page ${pageIdx + 1}/$pageCount • ${pagePatches.size} edit(s) • Offline Hindi/EN/Math"
            } else EprintLang.t("Offline patch & text editor • Gov IDs blocked", "ऑफ़लाइन पैच व टेक्स्ट एडिटर • सरकारी ID ब्लॉक"),
            onBack = onBack,
            trailing = {
                if (readyFile != null) {
                    if (pageCount > 1) {
                        IconButton(onClick = { if (!isBusy && pageIdx > 0) loadPage(readyFile!!, pageIdx - 1) }, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Default.ChevronLeft, null, tint = Color.White)
                        }
                        Text("${pageIdx + 1}/$pageCount", color = Color(0xFF2DD4BF), fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
                        IconButton(onClick = { if (!isBusy && pageIdx < pageCount - 1) loadPage(readyFile!!, pageIdx + 1) }, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Default.ChevronRight, null, tint = Color.White)
                        }
                    }
                    if (undoStack.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                val prev = undoStack.removeAt(undoStack.lastIndex)
                                patches.clear(); patches.addAll(prev)
                                selectedId = null
                                EprintHaptics.tick(view)
                            },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(Icons.Default.Undo, "Undo", tint = Color(0xFF2DD4BF), modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        )

        Box(
            modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds().background(Color(0xFF0E1B22)),
            contentAlignment = Alignment.Center
        ) {
            val bmp = pageBmp
            if (readyFile == null || bmp == null) {
                // Empty Picker with STRONG visible Hindi + English Policy Warning!
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(24.dp)
                ) {
                    Box(
                        modifier = Modifier.size(76.dp).background(Brush.linearGradient(listOf(Color(0xFFEF4444), Color(0xFFF97316))), CircleShape),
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
                    // Clear Usage Policy Card right ABOVE the Add button!
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = Color(0xFF13242E),
                        border = BorderStroke(1.2.dp, Color(0xFFF59E0B).copy(alpha = 0.7f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Default.Shield, null, tint = Color(0xFFFBBF24), modifier = Modifier.size(16.dp))
                                Text(
                                    EprintLang.t("Important Safety Notice", "ज़रूरी सुरक्षा सूचना"),
                                    color = Color(0xFFFDE68A),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.ExtraBold
                                )
                            }
                            Text(
                                "✅ सही उपयोग: रिज़्यूमे, आवेदन पत्र, इनवॉइस, नोट्स व फ़ॉर्म की छोटी गलतियाँ (हिंदी, English, Math) सुधारें।",
                                color = Color(0xFFCBD5E1),
                                fontSize = 11.sp,
                                lineHeight = 15.sp
                            )
                            Text(
                                "🚫 सख़्त मनाही: Aadhaar, PAN, Voter ID, Driving Licence, Passport या कोई भी सरकारी पहचान पत्र इसमें एडिट नहीं हो सकता। AI गार्ड इसे अपने-आप ब्लॉक कर देगा।",
                                color = Color(0xFFFCA5A5),
                                fontSize = 11.sp,
                                lineHeight = 15.sp,
                                fontWeight = FontWeight.SemiBold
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

                                fun sx(nx: Float) = imgL + nx * dw
                                fun sy(ny: Float) = imgT + ny * dh

                                // Hit-test selected patch corners/edges first, then any patch body
                                var hitPatchId: Long? = null
                                var hitHandle = PatchDragHandle.NONE
                                val curSel = patches.firstOrNull { it.id == selectedId && it.pageIndex == pageIdx }
                                if (curSel != null) {
                                    val cl = sx(curSel.left); val ct = sy(curSel.top)
                                    val cr = sx(curSel.right); val cb = sy(curSel.bottom)
                                    val mx = (cl + cr) * 0.5f; val my = (ct + cb) * 0.5f
                                    val corners = listOf(
                                        PatchDragHandle.TL to Offset(cl, ct),
                                        PatchDragHandle.TR to Offset(cr, ct),
                                        PatchDragHandle.BR to Offset(cr, cb),
                                        PatchDragHandle.BL to Offset(cl, cb)
                                    )
                                    val edges = listOf(
                                        PatchDragHandle.T to Offset(mx, ct),
                                        PatchDragHandle.B to Offset(mx, cb),
                                        PatchDragHandle.L to Offset(cl, my),
                                        PatchDragHandle.R to Offset(cr, my)
                                    )
                                    val nc = corners.minByOrNull { (it.second - down.position).getDistance() }
                                    val ne = edges.minByOrNull { (it.second - down.position).getDistance() }
                                    when {
                                        nc != null && (nc.second - down.position).getDistance() < 60f -> { hitPatchId = curSel.id; hitHandle = nc.first }
                                        ne != null && (ne.second - down.position).getDistance() < 52f -> { hitPatchId = curSel.id; hitHandle = ne.first }
                                        down.position.x in cl..cr && down.position.y in ct..cb -> { hitPatchId = curSel.id; hitHandle = PatchDragHandle.MOVE }
                                    }
                                }
                                if (hitPatchId == null) {
                                    val other = patches.lastOrNull { p ->
                                        p.pageIndex == pageIdx &&
                                            down.position.x in sx(p.left)..sx(p.right) &&
                                            down.position.y in sy(p.top)..sy(p.bottom)
                                    }
                                    if (other != null) {
                                        selectedId = other.id
                                        hitPatchId = other.id
                                        hitHandle = PatchDragHandle.MOVE
                                    }
                                }

                                var didPinch = false
                                var pushed = false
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
                                        val dx = (ch.position.x - ch.previousPosition.x) / dw.coerceAtLeast(1f)
                                        val dy = (ch.position.y - ch.previousPosition.y) / dh.coerceAtLeast(1f)
                                        if (!pushed && (dx != 0f || dy != 0f)) {
                                            pushUndo()
                                            pushed = true
                                        }
                                        val idx = patches.indexOfFirst { it.id == hitPatchId }
                                        if (idx >= 0) {
                                            val p = patches[idx]
                                            val minW = 0.04f; val minH = 0.018f
                                            patches[idx] = when (hitHandle) {
                                                PatchDragHandle.TL -> p.copy(left = (p.left + dx).coerceIn(0f, p.right - minW), top = (p.top + dy).coerceIn(0f, p.bottom - minH))
                                                PatchDragHandle.TR -> p.copy(right = (p.right + dx).coerceIn(p.left + minW, 1f), top = (p.top + dy).coerceIn(0f, p.bottom - minH))
                                                PatchDragHandle.BR -> p.copy(right = (p.right + dx).coerceIn(p.left + minW, 1f), bottom = (p.bottom + dy).coerceIn(p.top + minH, 1f))
                                                PatchDragHandle.BL -> p.copy(left = (p.left + dx).coerceIn(0f, p.right - minW), bottom = (p.bottom + dy).coerceIn(p.top + minH, 1f))
                                                PatchDragHandle.T -> p.copy(top = (p.top + dy).coerceIn(0f, p.bottom - minH))
                                                PatchDragHandle.B -> p.copy(bottom = (p.bottom + dy).coerceIn(p.top + minH, 1f))
                                                PatchDragHandle.L -> p.copy(left = (p.left + dx).coerceIn(0f, p.right - minW))
                                                PatchDragHandle.R -> p.copy(right = (p.right + dx).coerceIn(p.left + minW, 1f))
                                                PatchDragHandle.MOVE -> {
                                                    val pw = p.right - p.left
                                                    val ph = p.bottom - p.top
                                                    val nl = (p.left + dx).coerceIn(0f, 1f - pw)
                                                    val nt = (p.top + dy).coerceIn(0f, 1f - ph)
                                                    p.copy(left = nl, top = nt, right = nl + pw, bottom = nt + ph)
                                                }
                                                PatchDragHandle.NONE -> p
                                            }
                                        }
                                        ch.consume()
                                    } else if (!didPinch && zoom > 1.02f) {
                                        val ch = ev.changes.firstOrNull { it.pressed } ?: break
                                        val maxPx = ((zoom - 1f) * vw * 0.55f).coerceAtLeast(0f)
                                        val maxPy = ((zoom - 1f) * vh * 0.55f).coerceAtLeast(0f)
                                        pan = Offset(
                                            (pan.x + (ch.position.x - ch.previousPosition.x)).coerceIn(-maxPx, maxPx),
                                            (pan.y + (ch.position.y - ch.previousPosition.y)).coerceIn(-maxPy, maxPy)
                                        )
                                        ch.consume()
                                    }
                                } while (ev.changes.any { it.pressed })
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

                    // Draw live patches & text overlays on this page
                    patches.filter { it.pageIndex == pageIdx }.forEach { p ->
                        val cl = imgL + p.left * dw
                        val ct = imgT + p.top * dh
                        val cr = imgL + p.right * dw
                        val cb = imgT + p.bottom * dh
                        val rw = (cr - cl).coerceAtLeast(8f)
                        val rh = (cb - ct).coerceAtLeast(8f)
                        val ov = renderPatchOverlayBitmap(p, rw.roundToInt(), rh.roundToInt())
                        drawImage(
                            image = ov.asImageBitmap(),
                            dstOffset = IntOffset(cl.roundToInt(), ct.roundToInt()),
                            dstSize = IntSize(rw.roundToInt(), rh.roundToInt())
                        )
                        ov.recycle()

                        val isSel = p.id == selectedId
                        drawRect(
                            color = if (isSel) Color(0xFF2DD4BF) else Color(0x882DD4BF),
                            topLeft = Offset(cl, ct),
                            size = Size(rw, rh),
                            style = Stroke(width = if (isSel) 2.5f else 1f)
                        )
                        if (isSel) {
                            val mx = (cl + cr) * 0.5f; val my = (ct + cb) * 0.5f
                            val hl = 18f; val bh = 13f; val hw = 5f
                            drawLine(Color.White, Offset(cl, ct), Offset(cl + hl, ct), hw)
                            drawLine(Color.White, Offset(cl, ct), Offset(cl, ct + hl), hw)
                            drawLine(Color.White, Offset(cr, ct), Offset(cr - hl, ct), hw)
                            drawLine(Color.White, Offset(cr, ct), Offset(cr, ct + hl), hw)
                            drawLine(Color.White, Offset(cr, cb), Offset(cr - hl, cb), hw)
                            drawLine(Color.White, Offset(cr, cb), Offset(cr, cb - hl), hw)
                            drawLine(Color.White, Offset(cl, cb), Offset(cl + hl, cb), hw)
                            drawLine(Color.White, Offset(cl, cb), Offset(cl, cb - hl), hw)
                            drawLine(Color.White, Offset(mx - bh, ct), Offset(mx + bh, ct), hw, cap = StrokeCap.Round)
                            drawLine(Color.White, Offset(mx - bh, cb), Offset(mx + bh, cb), hw, cap = StrokeCap.Round)
                            drawLine(Color.White, Offset(cl, my - bh), Offset(cl, my + bh), hw, cap = StrokeCap.Round)
                            drawLine(Color.White, Offset(cr, my - bh), Offset(cr, my + bh), hw, cap = StrokeCap.Round)
                        }
                    }
                }
            }

            if (isBusy) PdfBusyPill(busyLabel)
        }

        if (readyFile != null) {
            EprintExpandableDrawer(
                expanded = drawerExpanded,
                onToggle = { drawerExpanded = !drawerExpanded; EprintHaptics.tick(view) },
                drawerLabel = if (selectedPatch != null) "Edit selected patch / text" else "+ Patch or + Text",
                expandedContent = {
                    // Add Patch / Edit Text / Auto Color / Delete
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                        Surface(
                            onClick = { addNewPatch(withText = false) },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF0F766E),
                            border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                Text("+ Patch", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        Surface(
                            onClick = {
                                if (selectedPatch != null) showTextEditor = true
                                else addNewPatch(withText = true)
                            },
                            shape = RoundedCornerShape(8.dp),
                            color = Color(0xFF0284C7),
                            border = BorderStroke(1.dp, Color(0xFF7DD3FC)),
                            modifier = Modifier.weight(1f)
                        ) {
                            Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                Text(if (selectedPatch != null) "Edit Text" else "+ Text", color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                        if (selectedPatch != null) {
                            Surface(
                                onClick = {
                                    val bmp = pageBmp ?: return@Surface
                                    pushUndo()
                                    val c = sampleSurroundingBgColor(bmp, selectedPatch.left, selectedPatch.top, selectedPatch.right, selectedPatch.bottom)
                                    updateSelected { it.copy(bgColor = c, useBgPatch = true) }
                                    EprintHaptics.tick(view)
                                    EprintNotifier.notifyInfo("Background color matched")
                                },
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFF152A35),
                                border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Box(Modifier.padding(vertical = 7.dp), contentAlignment = Alignment.Center) {
                                    Text("Auto BG", color = Color(0xFF2DD4BF), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            Surface(
                                onClick = {
                                    pushUndo()
                                    patches.removeAll { it.id == selectedPatch.id }
                                    selectedId = null
                                    EprintHaptics.tick(view)
                                },
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFF3B1A1F),
                                border = BorderStroke(1.dp, Color(0xFFF87171))
                            ) {
                                Icon(Icons.Default.DeleteOutline, "Delete", tint = Color(0xFFF87171), modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp).size(16.dp))
                            }
                        }
                    }

                    if (selectedPatch != null) {
                        // Patch BG color swatches + Text Style
                        Row(
                            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("BG", color = Color(0xFF94A3B8), fontSize = 9.5.sp, fontWeight = FontWeight.Bold)
                            listOf(
                                AndroidColor.WHITE,
                                AndroidColor.rgb(252, 248, 232),
                                AndroidColor.rgb(241, 245, 249),
                                AndroidColor.rgb(219, 234, 254)
                            ).forEach { col ->
                                Surface(
                                    onClick = { updateSelected { it.copy(bgColor = col, useBgPatch = true) }; EprintHaptics.tick(view) },
                                    color = Color(col),
                                    shape = CircleShape,
                                    border = BorderStroke(if (selectedPatch.useBgPatch && selectedPatch.bgColor == col) 2.dp else 1.dp, if (selectedPatch.useBgPatch && selectedPatch.bgColor == col) Color(0xFF2DD4BF) else Color(0xFF64748B)),
                                    modifier = Modifier.size(20.dp)
                                ) {}
                            }
                            Surface(
                                onClick = { updateSelected { it.copy(useBgPatch = !it.useBgPatch) }; EprintHaptics.tick(view) },
                                shape = RoundedCornerShape(6.dp),
                                color = if (!selectedPatch.useBgPatch) Color(0xFF0F766E) else Color(0xFF152A35),
                                border = BorderStroke(1.dp, Color(0xFF284656))
                            ) {
                                Text(if (selectedPatch.useBgPatch) "Patch On" else "No Patch", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp))
                            }
                            EditFontFamily.entries.forEach { ff ->
                                val sel = selectedPatch.fontFamily == ff
                                Surface(
                                    onClick = { updateSelected { it.copy(fontFamily = ff) }; EprintHaptics.tick(view) },
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (sel) Color(0xFF0F766E) else Color(0xFF152A35),
                                    border = BorderStroke(1.dp, if (sel) Color(0xFF2DD4BF) else Color(0xFF284656))
                                ) {
                                    Text(ff.label, color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp))
                                }
                            }
                            Surface(
                                onClick = { updateSelected { it.copy(isBold = !it.isBold) }; EprintHaptics.tick(view) },
                                shape = RoundedCornerShape(6.dp),
                                color = if (selectedPatch.isBold) Color(0xFFF59E0B) else Color(0xFF152A35)
                            ) {
                                Text("B", color = if (selectedPatch.isBold) Color(0xFF1C1917) else Color.White, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp))
                            }
                            Surface(
                                onClick = { updateSelected { it.copy(isItalic = !it.isItalic) }; EprintHaptics.tick(view) },
                                shape = RoundedCornerShape(6.dp),
                                color = if (selectedPatch.isItalic) Color(0xFFF59E0B) else Color(0xFF152A35)
                            ) {
                                Text("I", color = if (selectedPatch.isItalic) Color(0xFF1C1917) else Color.White, fontSize = 10.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                            }
                        }

                        // Text size + Text Color
                        Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            listOf(
                                AndroidColor.rgb(15, 23, 42),
                                AndroidColor.rgb(29, 78, 216),
                                AndroidColor.rgb(185, 28, 28),
                                AndroidColor.rgb(15, 118, 110)
                            ).forEach { col ->
                                Surface(
                                    onClick = { updateSelected { it.copy(textColor = col) }; EprintHaptics.tick(view) },
                                    color = Color(col),
                                    shape = CircleShape,
                                    border = BorderStroke(if (selectedPatch.textColor == col) 2.dp else 1.dp, if (selectedPatch.textColor == col) Color(0xFF2DD4BF) else Color.White.copy(alpha = 0.4f)),
                                    modifier = Modifier.size(20.dp)
                                ) {}
                            }
                            EditTextAlign.entries.forEach { al ->
                                val sel = selectedPatch.align == al
                                Surface(
                                    onClick = { updateSelected { it.copy(align = al) }; EprintHaptics.tick(view) },
                                    shape = RoundedCornerShape(6.dp),
                                    color = if (sel) Color(0xFF0284C7) else Color(0xFF152A35)
                                ) {
                                    Text(al.label, color = Color.White, fontSize = 9.5.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp))
                                }
                            }
                            Slider(
                                value = selectedPatch.fontSizeSp,
                                onValueChange = { nv -> updateSelected { it.copy(fontSizeSp = nv) } },
                                valueRange = 6f..34f,
                                colors = SliderDefaults.colors(thumbColor = Color(0xFF2DD4BF), activeTrackColor = Color(0xFF0F766E)),
                                modifier = Modifier.weight(1f).height(22.dp)
                            )
                        }
                    }
                },
                primaryContent = {
                    Surface(
                        onClick = { if (!isBusy) pdfPicker.launch(arrayOf("application/pdf")) },
                        shape = RoundedCornerShape(9.dp),
                        color = Color(0xFF1A3A4A),
                        border = BorderStroke(1.dp, Color(0xFF284656)),
                        modifier = Modifier.size(36.dp)
                    ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.FolderOpen, "New PDF", tint = Color.White, modifier = Modifier.size(18.dp)) } }
                    Button(
                        onClick = { saveOutput() },
                        enabled = !isBusy,
                        shape = RoundedCornerShape(9.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                        modifier = Modifier.weight(1f).height(36.dp)
                    ) {
                        Icon(Icons.Default.Download, null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("Save Edited PDF", fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold)
                    }
                    Surface(
                        onClick = { if (!isBusy) shareOutput() },
                        shape = RoundedCornerShape(9.dp),
                        color = Color(0xFF1A3A4A),
                        border = BorderStroke(1.dp, Color(0xFF2DD4BF)),
                        modifier = Modifier.size(36.dp)
                    ) { Box(contentAlignment = Alignment.Center) { Icon(Icons.Default.Share, "Share", tint = Color(0xFF2DD4BF), modifier = Modifier.size(18.dp)) } }
                }
            )
        }
    }

    // Text Input Dialog (Full Hindi, English & Math symbols!)
    if (showTextEditor && selectedPatch != null) {
        var txt by remember(selectedPatch.id) { mutableStateOf(selectedPatch.text) }
        Dialog(onDismissRequest = { showTextEditor = false }) {
            Surface(shape = RoundedCornerShape(18.dp), color = Color(0xFF13242E), border = BorderStroke(1.5.dp, Color(0xFF2DD4BF))) {
                Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Write Text (हिंदी / EN / Math)", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                    OutlinedTextField(
                        value = txt,
                        onValueChange = { txt = it },
                        label = { Text("Type text or math (+ − × ÷ ₹ %)", color = Color(0xFF2DD4BF), fontSize = 11.sp) },
                        maxLines = 5,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White,
                            focusedBorderColor = Color(0xFF2DD4BF),
                            unfocusedBorderColor = Color(0xFF64748B)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { showTextEditor = false }, modifier = Modifier.weight(1f)) {
                            Text("Cancel", color = Color(0xFFCBD5E1))
                        }
                        Button(
                            onClick = {
                                pushUndo()
                                updateSelected { it.copy(text = txt) }
                                showTextEditor = false
                                EprintHaptics.confirm(view)
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF10B981), contentColor = Color.White),
                            modifier = Modifier.weight(1f)
                        ) { Text("Apply", fontWeight = FontWeight.Bold) }
                    }
                }
            }
        }
    }

    // Blocked Government ID Warning Glass Dialog!
    if (blockedGovIdReason != null) {
        Dialog(onDismissRequest = { blockedGovIdReason = null }) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = Color(0xF51A1014),
                border = BorderStroke(1.8.dp, Color(0xFFEF4444))
            ) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        modifier = Modifier.size(52.dp).background(Color(0xFFEF4444).copy(alpha = 0.2f), CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.GppBad, null, tint = Color(0xFFF87171), modifier = Modifier.size(30.dp))
                    }
                    Text("Edit Blocked!", color = Color(0xFFFCA5A5), fontWeight = FontWeight.ExtraBold, fontSize = 18.sp)
                    Text(
                        "AI Guard detected: $blockedGovIdReason",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.5.sp,
                        textAlign = TextAlign.Center
                    )
                    Text(
                        "सुरक्षा और कानून के कारण सरकारी पहचान पत्र (Aadhaar, PAN, Voter ID, Driving Licence, Passport) इस टूल में एडिट नहीं किए जा सकते। यह फ़ाइल ऐप से हटा दी गई है।",
                        color = Color(0xFFCBD5E1),
                        fontSize = 11.5.sp,
                        lineHeight = 16.sp,
                        textAlign = TextAlign.Center
                    )
                    Button(
                        onClick = { blockedGovIdReason = null },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFEF4444), contentColor = Color.White),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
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
            onDismiss = { showUnlockDialog = false; unlockError = null; lockedTempFile = null },
            onUnlock = { pw -> lockedTempFile?.let { ingest(it, fileName, pw) } }
        )
    }
}
